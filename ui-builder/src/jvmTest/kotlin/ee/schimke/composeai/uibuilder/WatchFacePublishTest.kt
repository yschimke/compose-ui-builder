@file:OptIn(ExperimentalTestApi::class)

package ee.schimke.composeai.uibuilder

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.editor.TestOnWatchPanel
import ee.schimke.composeai.uibuilder.editor.WATCH_FACE_PUBLISH_OWNER_ONLY
import ee.schimke.composeai.uibuilder.editor.WatchFacePublication
import ee.schimke.composeai.uibuilder.editor.WatchFacePublicationAnswer
import ee.schimke.composeai.uibuilder.editor.WatchFacePublicationBuild
import ee.schimke.composeai.uibuilder.editor.WatchFacePublishController
import ee.schimke.composeai.uibuilder.editor.WatchFacePublishHost
import ee.schimke.composeai.uibuilder.editor.WatchFacePublishView
import ee.schimke.composeai.uibuilder.editor.WatchFacePushCapability
import ee.schimke.composeai.uibuilder.editor.buildChipText
import ee.schimke.composeai.uibuilder.editor.parseWatchFacePublication
import ee.schimke.composeai.uibuilder.editor.parseWatchFacePushCapability
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield

/** "Test on your watch" against compose-preview-server's `watch-face-publication` route. */
val WatchFacePublishTest by testSuite {
  test("the server's publication decodes") {
    val publication = parseWatchFacePublication(PUBLICATION)
    assertEquals(true, publication.published)
    assertEquals(3, publication.version)
    assertEquals(41, publication.revision)
    assertEquals("public", publication.visibility)
    assertEquals("ready", publication.apk?.status)
    assertEquals(listOf("error[wff-validator]: x"), publication.refusal)
    assertEquals("queued", publication.build?.state)
    assertEquals(2, publication.build?.queueAhead)
  }

  test("the status route's capability decodes, and its absence hides the step") {
    val status =
      """{"available":true,"watchFacePush":{"publicationPath":"/api/x","canPublish":true}}"""
    assertEquals(WatchFacePushCapability("/api/x", true), parseWatchFacePushCapability(status))
    assertNull(parseWatchFacePushCapability("""{"available":true}"""))
  }

  test("no capability hides the step and a reader is told why not") {
    runBlocking {
      val hidden = WatchFacePublishController(WatchFacePublishFakeHost(capability = null), this)
      hidden.load()
      assertEquals(WatchFacePublishView.Hidden, hidden.view.value)

      val reader =
        WatchFacePublishController(
          WatchFacePublishFakeHost(WatchFacePushCapability("/p", false)),
          this,
        )
      reader.load()
      assertEquals(
        WatchFacePublishView.NotAllowed(WATCH_FACE_PUBLISH_OWNER_ONLY),
        reader.view.value,
      )
    }
  }

  test("a local design says why before asking the server") {
    runBlocking {
      val host = WatchFacePublishFakeHost(unavailableReason = "kept in this browser")
      val controller = WatchFacePublishController(host, this)
      controller.load()
      assertEquals(WatchFacePublishView.NotAllowed("kept in this browser"), controller.view.value)
      assertEquals(0, host.reads)
    }
  }

  test("a refused publish keeps what is on watches and shows the diagnostics") {
    runBlocking {
      val host = WatchFacePublishFakeHost()
      val design = CoroutineScope(coroutineContext + Job())
      val controller = WatchFacePublishController(host, design)
      controller.load()
      host.next = WatchFacePublicationAnswer.PackagingFailed("refused", listOf("error[aapt2]: x"))
      controller.publish("private")
      design.coroutineContext[Job]!!.children.forEach { it.join() }
      val ready = assertIs<WatchFacePublishView.Ready>(controller.view.value)
      assertEquals(3, ready.publication.version)
      assertEquals(listOf("error[aapt2]: x"), ready.failure?.diagnostics)
      assertEquals(listOf("private"), host.published)
      design.cancel()
    }
  }

  test("publish sends the chosen visibility and an older pinned revision says so") {
    runComposeUiTest {
      var sent: String? = null
      setContent {
        MaterialTheme {
          TestOnWatchPanel(
            view = WatchFacePublishView.Ready(PUBLISHED.copy(revision = 9)),
            revision = 12,
            watchesLinked = false,
            onPublish = { sent = it },
            onUnpublish = {},
          )
        }
      }
      onNodeWithText("Watches have revision 9", substring = true).assertExists()
      onNodeWithText("Get it on Google Play").assertExists()
      onNodeWithText("Every watch").performClick()
      onNodeWithText("Publish revision 12").performClick()
      assertEquals("public", sent)
    }
  }

  test("the chip says where the background build is") {
    val now = 1_000_000L
    fun chip(build: WatchFacePublicationBuild) = buildChipText(build, now, publishedVersion = 6)
    assertEquals(
      "Builds in 8 min",
      chip(WatchFacePublicationBuild("pending", scheduledAtEpochMillis = now + 8 * 60_000)),
    )
    assertEquals("Queued, 1 ahead", chip(WatchFacePublicationBuild("queued", queueAhead = 1)))
    assertEquals("Queued, next", chip(WatchFacePublicationBuild("queued", queueAhead = 0)))
    assertEquals("Packaging…", chip(WatchFacePublicationBuild("building")))
    assertEquals("On your watch: v7", chip(WatchFacePublicationBuild("built", version = 7)))
    assertEquals("On your watch: v6", chip(WatchFacePublicationBuild("built")))
    assertEquals(
      "Refused: error[aapt2]: x",
      chip(WatchFacePublicationBuild("refused", diagnostics = listOf("error[aapt2]: x"))),
    )
    assertEquals(
      "Build failed, retrying in 2 min",
      chip(WatchFacePublicationBuild("failed", nextRetryAtEpochMillis = now + 90_000)),
    )
    assertNull(buildChipText(null, now, 6))
  }

  test("a queued build is read again until it is built, and then left alone") {
    runBlocking {
      val host = WatchFacePublishFakeHost()
      val design = CoroutineScope(coroutineContext + Job())
      val controller = WatchFacePublishController(host, design, now = { 0L })
      host.reads = 0
      host.publications +=
        listOf(
          PUBLISHED.copy(build = WatchFacePublicationBuild("queued", queueAhead = 1)),
          PUBLISHED.copy(build = WatchFacePublicationBuild("building")),
          PUBLISHED.copy(version = 4, build = WatchFacePublicationBuild("built", version = 4)),
        )
      withTimeout(60_000) {
        controller.load()
        while (
          (controller.view.value as? WatchFacePublishView.Ready)?.publication?.build?.state !=
            "built"
        ) {
          delay(100)
        }
      }
      // The load and two follow-up reads; a built state schedules nothing more.
      assertEquals(3, host.publicationReads)
      assertTrue(design.coroutineContext[Job]!!.children.none { it.isActive })
      design.cancel()
    }
  }

  test("a failed read keeps following a build") {
    runBlocking {
      val host = WatchFacePublishFakeHost()
      val design = CoroutineScope(coroutineContext + Job())
      val controller = WatchFacePublishController(host, design, now = { 0L })
      host.publications +=
        listOf(
          PUBLISHED.copy(build = WatchFacePublicationBuild("building")),
          PUBLISHED.copy(version = 4, build = WatchFacePublicationBuild("built", version = 4)),
        )
      // The first follow-up read fails; the next one, on the same schedule, finds the build done.
      host.failReads = setOf(1)
      withTimeout(60_000) {
        controller.load()
        while (
          (controller.view.value as? WatchFacePublishView.Ready)?.publication?.build?.state !=
            "built"
        ) {
          delay(100)
        }
      }
      assertEquals(3, host.publicationReads)
      design.cancel()
    }
  }

  test("a refresh that lands after a publish does not undo it") {
    runBlocking {
      val host = WatchFacePublishFakeHost()
      val design = CoroutineScope(coroutineContext + Job())
      val controller = WatchFacePublishController(host, design, now = { 0L })
      controller.load()
      // A focus refresh goes out and is held, reading the publication as it was (version 3).
      val gate = CompletableDeferred<Unit>()
      host.beforeRead = { gate.await() }
      controller.refresh()
      yield()
      // A publish starts and lands while that read is out.
      host.next = WatchFacePublicationAnswer.Ok(PUBLISHED.copy(version = 4))
      controller.publish("private")
      while ((controller.view.value as? WatchFacePublishView.Ready)?.busy != false) yield()
      gate.complete(Unit)
      design.coroutineContext[Job]!!.children.forEach { it.join() }
      assertEquals(
        4,
        assertIs<WatchFacePublishView.Ready>(controller.view.value).publication.version,
      )
      design.cancel()
    }
  }

  test("a publish that fails keeps following the build already running") {
    runBlocking {
      val host = WatchFacePublishFakeHost()
      val design = CoroutineScope(coroutineContext + Job())
      val controller = WatchFacePublishController(host, design, now = { 0L })
      host.publications +=
        listOf(
          PUBLISHED.copy(build = WatchFacePublicationBuild("building")),
          PUBLISHED.copy(version = 4, build = WatchFacePublicationBuild("built", version = 4)),
        )
      controller.load()
      // The publish request is held open until the build's next poll has come and gone (it lands
      // while the change is in flight, so it leaves the following to the change), and then dies on
      // the network.
      val held = CompletableDeferred<Unit>()
      host.publishGate = held
      host.publishFails = true
      controller.publish("private")
      withTimeout(60_000) {
        while (host.publicationReads < 2) delay(100)
        held.complete(Unit)
        while (
          (controller.view.value as? WatchFacePublishView.Ready)?.publication?.build?.state !=
            "built"
        ) {
          delay(100)
        }
      }
      design.cancel()
    }
  }
}

private class WatchFacePublishFakeHost(
  private val capability: WatchFacePushCapability? = WatchFacePushCapability("/p", true),
  override val unavailableReason: String? = null,
) : WatchFacePublishHost {
  var reads = 0
  var next: WatchFacePublicationAnswer = WatchFacePublicationAnswer.Ok(PUBLISHED)
  val published = mutableListOf<String>()

  override suspend fun capability(): WatchFacePushCapability? {
    reads++
    return capability
  }

  /** Answered in order by successive reads; the last one repeats. */
  val publications = mutableListOf<WatchFacePublication>()
  var publicationReads = 0

  /** Reads (by index) that throw, as a dropped connection would. */
  var failReads = emptySet<Int>()

  /** Runs before each read, so a test can hold one out. */
  var beforeRead: suspend () -> Unit = {}

  override suspend fun publication(): WatchFacePublicationAnswer {
    beforeRead()
    if (publicationReads in failReads) {
      publicationReads++
      error("connection reset")
    }
    val answer = publications.getOrNull(publicationReads) ?: publications.lastOrNull() ?: PUBLISHED
    publicationReads++
    return WatchFacePublicationAnswer.Ok(answer)
  }

  var publishFails = false
  var publishGate: CompletableDeferred<Unit>? = null

  override suspend fun publish(visibility: String): WatchFacePublicationAnswer {
    publishGate?.await()
    if (publishFails) error("connection reset")
    published += visibility
    return next
  }

  override suspend fun unpublish() = next
}

private val PUBLISHED =
  WatchFacePublication(
    designId = "aurora",
    published = true,
    version = 3,
    revision = 12,
    visibility = "private",
    requestedVisibility = "private",
  )

private val PUBLICATION =
  """
  {"schema":"compose-preview/watchface-push-publication/v1","designId":"aurora",
   "published":true,"version":3,"revision":41,"visibility":"public",
   "requestedVisibility":"public","automatic":false,"faceName":"aurora",
   "packageName":"ee.schimke.watchface.push.watchfacepush.aurora",
   "apk":{"status":"ready","sha256":"ab","sizeBytes":18213},
   "refusal":["error[wff-validator]: x"],
   "build":{"state":"queued","queueAhead":2,"automatic":false,"diagnostics":[]},
   "apk2":{"ignored":true}}
  """
    .trimIndent()
