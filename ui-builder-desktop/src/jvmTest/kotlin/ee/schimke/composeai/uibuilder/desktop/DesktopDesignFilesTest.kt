package ee.schimke.composeai.uibuilder.desktop

import de.infix.testBalloon.framework.core.TestConfig
import de.infix.testBalloon.framework.core.testScope
import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.editor.EditorSubmission
import ee.schimke.composeai.uibuilder.editor.UiBuilderEditorEvent
import ee.schimke.composeai.uibuilder.editor.UiBuilderEditorReducer
import ee.schimke.composeai.uibuilder.editor.screenEnvironmentSettings
import ee.schimke.composeai.uibuilder.export.toDesignDocumentV1
import ee.schimke.composeai.uibuilder.export.toUiBuilderDocument
import ee.schimke.composeai.uibuilder.host.DesignFiles
import ee.schimke.composeai.uibuilder.host.OfflineCatalog
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout

val DesktopDesignFilesTest by
  testSuite(testConfig = TestConfig.testScope(isEnabled = false)) {
    test("production file survives an actual editor command and native session reload") {
      val fixture =
        checkNotNull(object {}.javaClass.classLoader.getResource("production-editor.uid"))
          .readText()
      val original =
        ee.schimke.composeai.uibuilder.export.production.ProductionUidFiles.decode(fixture)
      val path = Files.createTempDirectory("production-desktop").resolve("EpisodeCard.uid")
      try {
        Files.writeString(path, fixture)
        openDesktopSession(DesktopDesign.File(path), path.parent, remoteServer = null).use { session
          ->
          val height = editHeight(session)
          withTimeout(10.seconds) {
            while (DesignFiles.read(path).revision == original.design!!.revision) delay(20)
          }
          val saved =
            ee.schimke.composeai.uibuilder.export.production.ProductionUidFiles.decode(
              Files.readString(path),
            )
          assertEquals(original.copy(design = saved.design), saved)
          assertEquals(height, DesignFiles.read(path).screenEnvironmentSettings().heightDp)
        }
        openDesktopSession(DesktopDesign.File(path), path.parent, remoteServer = null).use { session
          ->
          val reloaded =
            withTimeout(10.seconds) { session.snapshot.filterNotNull().first() }
              .snapshot
              .state
              .document
          // The service stamps its snapshot on open; compare authored layout fields.
          assertEquals(DesignFiles.read(path), reloaded.toUiBuilderDocument())
        }
      } finally {
        path.parent.toFile().deleteRecursively()
      }
    }

    test("a written design reads back as the same document") {
      val path = Files.createTempDirectory("ui-builder-files").resolve("design.uid")

      DesignFiles.write(path, seed.toDesignDocumentV1())

      assertEquals(seed.toDesignDocumentV1(), DesignFiles.read(path).toDesignDocumentV1())
      assertEquals(
        listOf("design.uid"),
        Files.list(path.parent).map { it.fileName.toString() }.toList(),
      )
    }

    test("a file with a schema this editor cannot write back is refused") {
      val path = Files.createTempDirectory("ui-builder-files").resolve("future.uid")
      DesignFiles.write(
        path,
        seed.toDesignDocumentV1().copy(schema = "compose-ui-builder-document/v9"),
      )

      assertFailsWith<IllegalArgumentException> { DesignFiles.read(path) }
    }

    test("edits to an opened design file are written back to it") {
      val path = Files.createTempDirectory("ui-builder-files").resolve("design.uid")
      DesignFiles.write(path, seed.toDesignDocumentV1())

      openDesktopSession(DesktopDesign.File(path), path.parent, remoteServer = null).use { session
        ->
        val document =
          withTimeout(10.seconds) { session.snapshot.filterNotNull().first() }
            .snapshot
            .state
            .document
            .toUiBuilderDocument()
        val reducer = UiBuilderEditorReducer(session.catalog, "file-test", "file-test")
        val initial = reducer.initial(document)
        val settings = document.screenEnvironmentSettings()
        val edited =
          reducer.reduce(
            initial,
            UiBuilderEditorEvent.UpdateEnvironment(settings.copy(heightDp = settings.heightDp + 2)),
          )
        session.submit(
          assertIs<EditorSubmission.Batch>(
            reducer.acceptedSubmission(initial, edited),
            edited.lastOutcome.toString(),
          ),
        )

        withTimeout(10.seconds) {
          while (DesignFiles.read(path).revision == document.revision) delay(20)
        }
        assertEquals(
          settings.heightDp + 2,
          DesignFiles.read(path).screenEnvironmentSettings().heightDp,
        )
      }
    }

    test("an edit made just before the design is closed still reaches the file") {
      val path = Files.createTempDirectory("ui-builder-files").resolve("design.uid")
      DesignFiles.write(path, seed.toDesignDocumentV1())

      // New or Open right after an edit closes the session with that edit still queued.
      val expected =
        openDesktopSession(DesktopDesign.File(path), path.parent, remoteServer = null).use {
          editHeight(it)
        }

      assertEquals(expected, DesignFiles.read(path).screenEnvironmentSettings().heightDp)
    }

    test("an edit never overwrites a file changed on disk since it was opened") {
      val path = Files.createTempDirectory("ui-builder-files").resolve("design.uid")
      DesignFiles.write(path, seed.toDesignDocumentV1())

      openDesktopSession(DesktopDesign.File(path), path.parent, remoteServer = null).use { session
        ->
        withTimeout(10.seconds) { session.snapshot.filterNotNull().first() }
        // An agent or `git checkout` rewrites the file while it is open.
        val external = seed.toDesignDocumentV1().copy(title = "Changed elsewhere")
        DesignFiles.write(path, external)

        editHeight(session)

        val failure = withTimeout(10.seconds) { session.failure.filterNotNull().first() }
        assertTrue("changed on disk" in failure, failure)
        assertEquals("Changed elsewhere", DesignFiles.read(path).title)
      }
    }

    test("a save by another process right after this one is not adopted as this editor's own") {
      val path = Files.createTempDirectory("ui-builder-files").resolve("design.uid")
      DesignFiles.write(path, seed.toDesignDocumentV1())
      val guard = ee.schimke.composeai.uibuilder.host.DesignFileGuard(path)

      guard.write(seed.toDesignDocumentV1().copy(title = "Ours"))
      // Another writer lands after ours; the next write here must see it as a change.
      DesignFiles.write(path, seed.toDesignDocumentV1().copy(title = "Theirs"))

      assertFailsWith<IllegalStateException> {
        guard.write(seed.toDesignDocumentV1().copy(title = "Ours again"))
      }
      assertEquals("Theirs", DesignFiles.read(path).title)
    }

    test("a design file combines with the flags in any order") {
      assertNull(DesktopLaunchOptions.parse(emptyArray()).designFile)
      assertEquals(
        DesktopLaunchOptions("https://preview.example", designFile = Path.of("a.uid")),
        DesktopLaunchOptions.parse(arrayOf("a.uid", "--server", "https://preview.example")),
      )
      assertEquals(
        DesktopLaunchOptions(null, OfflineCatalog.WEAR_M3, Path.of("a.uid")),
        DesktopLaunchOptions.parse(arrayOf("--catalog", "wear-m3", "a.uid")),
      )
      assertFailsWith<IllegalArgumentException> {
        DesktopLaunchOptions.parse(arrayOf("a.uid", "b.uid"))
      }
    }

    test("an added design takes the next free id") {
      val designs = ee.schimke.composeai.uibuilder.UidDesignCollection(seed.id, listOf(seed))
      assertEquals("design-2", nextDesignId(designs))
      assertEquals(
        "design-3",
        nextDesignId(designs.plus(seed.copy(id = "design-2")).plus(seed.copy(id = "design-4"))),
      )
    }
  }

private val catalog = OfflineCatalog.WEAR_M3.capabilityCatalog()

private val seed =
  OfflineCatalog.WEAR_M3.seed(
    designId = "file-test",
    catalogRevision = catalog.benchmark.catalogRevision,
    nativeRuntimeId = catalog.benchmark.nativeRuntimeId,
  )

/** Opens [path], waits for it, and submits one edit that grows the screen by 2dp. */
private suspend fun editHeight(
  session: ee.schimke.composeai.uibuilder.host.UiBuilderSession,
): Int {
  val document =
    withTimeout(10.seconds) { session.snapshot.filterNotNull().first() }
      .snapshot
      .state
      .document
      .toUiBuilderDocument()
  val reducer = UiBuilderEditorReducer(session.catalog, "file-test", "file-test")
  val initial = reducer.initial(document)
  val settings = document.screenEnvironmentSettings()
  val edited =
    reducer.reduce(
      initial,
      UiBuilderEditorEvent.UpdateEnvironment(settings.copy(heightDp = settings.heightDp + 2)),
    )
  session.submit(
    assertIs<EditorSubmission.Batch>(
      reducer.acceptedSubmission(initial, edited),
      edited.lastOutcome.toString(),
    ),
  )
  return settings.heightDp + 2
}
