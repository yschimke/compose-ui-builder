package ee.schimke.composeai.uibuilder.local

import ee.schimke.composeai.uibuilder.protocol.CatalogBenchmarkV1
import ee.schimke.composeai.uibuilder.protocol.CatalogCapabilityV1
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * The one thing an offline session can't derive: the catalog that gives a design's ids and values
 * meaning. Without a remembered copy, an offline reload has a document it can't draw.
 */
class CachingLocalCatalogSourceTest {
  private val storage = InMemoryLocalDesignStorage()
  private var online = true
  private val source =
    CachingLocalCatalogSource(
      storage,
      { if (online) listOf(catalog) else throw IllegalStateException("no network") },
    )

  @Test
  fun `the network answer is preferred and remembered, and serves the next offline open`() =
    runBlocking {
      assertEquals(listOf(catalog), source.catalogs())
      assertFalse(source.servedFromStorage)

      online = false

      assertEquals(listOf(catalog), source.catalogs())
      assertTrue(source.servedFromStorage)
    }

  @Test
  fun `a browser that never saw a catalog says so rather than pretending`() = runBlocking {
    online = false

    val failure = assertFailsWith<LocalDesignStorageException> { source.catalogs() }

    assertTrue(failure.message!!.contains("no stored catalog"))
  }

  @Test
  fun `an answer already stored from the same bytes is not encoded and written again`() =
    runBlocking {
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
      assertEquals(
        listOf(
          CachingLocalCatalogSource.CATALOG_KEY,
          CachingLocalCatalogSource.CATALOG_FINGERPRINT_KEY,
        ),
        writes,
      )

      writes.clear()
      fingerprinted.catalogs()
      assertEquals(emptyList(), writes, "an unchanged answer is not rewritten")

      print = "answer-2"
      fingerprinted.catalogs()
      assertEquals(
        listOf(
          CachingLocalCatalogSource.CATALOG_KEY,
          CachingLocalCatalogSource.CATALOG_FINGERPRINT_KEY,
        ),
        writes,
      )
      assertEquals("answer-2", storage.read(CachingLocalCatalogSource.CATALOG_FINGERPRINT_KEY))

      // An answer with no fingerprint (the POST fallback) is written, and clears the old one, so a
      // later answer that happens to match it cannot skip a list it never stored.
      writes.clear()
      print = null
      fingerprinted.catalogs()
      assertEquals(listOf(CachingLocalCatalogSource.CATALOG_KEY), writes)
      assertNull(storage.read(CachingLocalCatalogSource.CATALOG_FINGERPRINT_KEY))
    }

  @Test
  fun `a matching fingerprint without a stored list still writes the list`() = runBlocking {
    storage.write(CachingLocalCatalogSource.CATALOG_FINGERPRINT_KEY, "answer")
    CachingLocalCatalogSource(storage, { listOf(catalog) }) { "answer" }.catalogs()

    online = false
    assertEquals(listOf(catalog), source.catalogs())
  }

  private companion object {
    val catalog =
      CatalogCapabilityV1.Builder(
          "compose-ui-builder-catalog/v1",
          CatalogBenchmarkV1.Builder("test", "test", "m3-catalog", "test", "test").build(),
          emptyList(),
        )
        .build()
  }
}
