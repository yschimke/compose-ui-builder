package ee.schimke.composeai.uibuilder.host

import ee.schimke.composeai.uibuilder.capability.CapabilityCatalogParser
import ee.schimke.composeai.uibuilder.client.toProtocolSubmission
import ee.schimke.composeai.uibuilder.editor.EditorSubmission
import ee.schimke.composeai.uibuilder.editor.UiBuilderEditorEvent
import ee.schimke.composeai.uibuilder.editor.UiBuilderEditorReducer
import ee.schimke.composeai.uibuilder.editor.screenEnvironmentSettings
import ee.schimke.composeai.uibuilder.export.toUiBuilderDocument
import ee.schimke.composeai.uibuilder.local.InMemoryLocalDesignStorage
import ee.schimke.composeai.uibuilder.local.LocalDesignStore
import ee.schimke.composeai.uibuilder.local.LocalUiBuilderService
import ee.schimke.composeai.uibuilder.protocol.AcceptedOutcomeV1
import ee.schimke.composeai.uibuilder.protocol.ApplyOperationRequestV1
import ee.schimke.composeai.uibuilder.protocol.CatalogCapabilityV1
import ee.schimke.composeai.uibuilder.protocol.DeltaDesignUpdateV1
import ee.schimke.composeai.uibuilder.protocol.DesignCommandV1
import ee.schimke.composeai.uibuilder.protocol.DesignSubmissionV1
import ee.schimke.composeai.uibuilder.protocol.DesignUpdateEnvelopeV1
import ee.schimke.composeai.uibuilder.protocol.HttpRequestEnvelopeV1
import ee.schimke.composeai.uibuilder.protocol.HttpResponseEnvelopeV1
import ee.schimke.composeai.uibuilder.protocol.OperationOutcomeResponseV1
import ee.schimke.composeai.uibuilder.protocol.RedoCommandV1
import ee.schimke.composeai.uibuilder.protocol.ServiceDeltaV1
import ee.schimke.composeai.uibuilder.protocol.SnapshotResponseV1
import ee.schimke.composeai.uibuilder.protocol.UndoCommandV1
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json

class RemoteUiBuilderSessionReconnectTest {

  @Test
  fun `reconnects after socket drop, commits queued local edit without duplication, and advances cursor without rewinding`() =
    runBlocking {
      val designId = "reconnect-design"
      LoopbackUiBuilderServer(designId).use { server ->
        val initialSnapshot = server.seedDesign()
        val initialRevision = initialSnapshot.snapshot.state.document.revision
        val initialSequence = initialSnapshot.snapshot.state.lastSequence
        val initialSettings =
          initialSnapshot.snapshot.state.document.toUiBuilderDocument().screenEnvironmentSettings()

        val session = server.openSession()
        try {
          val opened = withTimeout(10.seconds) { session.snapshot.filterNotNull().first() }
          assertEquals(initialRevision, opened.snapshot.state.document.revision)
          awaitCondition("initial update WebSocket connection") {
            server.updateStreamCursors.size == 1 && server.openUpdateSocketsCount() == 1
          }
          assertEquals(listOf<Long?>(initialSequence), server.updateStreamCursors.toList())

          // Simulate a network outage: drop the active update socket and reject new connections.
          server.outage = true
          server.dropUpdateSockets()

          awaitCondition("disconnect status reported while keeping snapshot") {
            session.failure.value?.contains("Disconnected") == true
          }
          assertNotNull(session.snapshot.value)

          // While disconnected, another collaborator advances the design on the server.
          val remoteSettings = initialSettings.copy(widthDp = initialSettings.widthDp + 12)
          server.applyRemoteEdit(
            actorId = "remote-collaborator",
            clientId = "remote-browser",
            event = UiBuilderEditorEvent.UpdateEnvironment(remoteSettings),
          )

          // Meanwhile the local IDE user submits an edit while disconnected.
          val localDocument = opened.snapshot.state.document.toUiBuilderDocument()
          val reducer = UiBuilderEditorReducer(session.catalog, "local-actor", "local-client")
          val initialState = reducer.initial(localDocument)
          val localTargetHeight = initialSettings.heightDp + 24
          val editedState =
            reducer.reduce(
              initialState,
              UiBuilderEditorEvent.UpdateEnvironment(
                initialSettings.copy(heightDp = localTargetHeight),
              ),
            )
          val localSubmission =
            assertIs<EditorSubmission.Batch>(reducer.acceptedSubmission(initialState, editedState))

          val droppedBeforeSubmit = server.droppedConnections.get()
          session.submit(localSubmission)

          // Wait until at least one retry hits the outage so we know the edit is queued & retrying.
          awaitCondition("queued edit retries against outage") {
            server.droppedConnections.get() > droppedBeforeSubmit + 1
          }

          // Restore connectivity, but drop the HTTP response for the very first ApplyOperation
          // AFTER the server commits it, forcing executeRetryingTransport to resend the identical
          // submission and proving idempotent replay (no duplicate operation).
          server.dropNextApplyResponse.set(true)
          server.outage = false

          awaitCondition("local and remote edits converge after reconnect") {
            val doc = session.snapshot.value?.snapshot?.state?.document?.toUiBuilderDocument()
            val env = doc?.screenEnvironmentSettings()
            env?.widthDp == remoteSettings.widthDp && env.heightDp == localTargetHeight
          }
          awaitCondition("update stream reopens after snapshot refresh") {
            server.updateStreamCursors.size >= 2 && server.openUpdateSocketsCount() == 1
          }
          awaitCondition("connection failure clears after recovery") {
            session.failure.value == null
          }

          // 1. No duplicate operation submission: every retry used the same operationId, the first
          // applied once, and the retry replayed idempotently.
          val localApplies = server.recordedApplies.filter { it.actorId == session.actorId }
          assertTrue(
            localApplies.size >= 2,
            "expected at least 2 apply attempts (dropped response + retry), got $localApplies",
          )
          assertEquals(
            1,
            localApplies.map { it.operationId }.distinct().size,
            "retries must reuse the same operationId: $localApplies",
          )
          assertFalse(localApplies.first().idempotentReplay)
          assertTrue(localApplies.drop(1).all { it.idempotentReplay })
          assertEquals(
            initialRevision + 2,
            session.snapshot.value?.snapshot?.state?.document?.revision,
            "expected exactly 1 remote edit + 1 local edit (no duplicate commit)",
          )

          // 2. No sequence cursor rewind: reconnect cursor advanced past initialSequence.
          val cursors = server.updateStreamCursors.map { requireNotNull(it) }
          assertTrue(cursors.size >= 2, "expected initial + reconnected cursor, got $cursors")
          assertTrue(
            cursors.zipWithNext().all { (previous, next) -> next >= previous },
            "sequence cursor must never rewind: $cursors",
          )
          assertTrue(
            cursors.last() > initialSequence,
            "reconnected cursor must advance past initialSequence ($initialSequence): $cursors",
          )
        } finally {
          session.close()
        }

        // 3. Clean disposal: all sockets close and no further HTTP or WS traffic arrives.
        awaitCondition("all sockets closed on disposal") {
          server.openUpdateSocketsCount() == 0 && server.openCommentSocketsCount() == 0
        }
        val httpAfterClose = server.httpRequests.get()
        val wsAfterClose = server.updateStreamCursors.size
        delay(150.milliseconds)
        assertEquals(httpAfterClose, server.httpRequests.get(), "no HTTP requests after close")
        assertEquals(
          wsAfterClose,
          server.updateStreamCursors.size,
          "no WebSocket reconnects after close",
        )
      }
    }

  @Test
  fun `snapshot-required delta gap refreshes snapshot and reopens update stream at the new cursor`() =
    runBlocking {
      val designId = "snapshot-gap-design"
      LoopbackUiBuilderServer(designId).use { server ->
        val initialSnapshot = server.seedDesign()
        val initialSequence = initialSnapshot.snapshot.state.lastSequence
        val initialSettings =
          initialSnapshot.snapshot.state.document.toUiBuilderDocument().screenEnvironmentSettings()

        val session = server.openSession()
        try {
          withTimeout(10.seconds) { session.snapshot.filterNotNull().first() }
          awaitCondition("initial update stream connected") {
            server.updateStreamCursors.size == 1 && server.openUpdateSocketsCount() == 1
          }

          // Advance the server by 2 remote edits.
          server.applyRemoteEdit(
            actorId = "remote-1",
            clientId = "remote-client-1",
            event =
              UiBuilderEditorEvent.UpdateEnvironment(
                initialSettings.copy(widthDp = initialSettings.widthDp + 10),
              ),
          )
          val latestSnapshot =
            server.applyRemoteEdit(
              actorId = "remote-2",
              clientId = "remote-client-2",
              event =
                UiBuilderEditorEvent.UpdateEnvironment(
                  initialSettings.copy(
                    widthDp = initialSettings.widthDp + 10,
                    heightDp = initialSettings.heightDp + 10,
                  ),
                ),
            )
          val latestSequence = latestSnapshot.snapshot.state.lastSequence
          assertTrue(latestSequence >= initialSequence + 2)

          // Push a non-contiguous delta to trigger UiBuilderClientUpdate.SnapshotRequired.
          server.pushUpdate(
            DesignUpdateEnvelopeV1(
              designId = designId,
              update =
                DeltaDesignUpdateV1(
                  ServiceDeltaV1(
                    designId = designId,
                    afterSequence = initialSequence + 1,
                    throughSequence = latestSequence,
                    currentRevision = latestSnapshot.snapshot.state.document.revision,
                    retainedFromSequence = initialSequence + 1,
                    operations = emptyList(),
                  ),
                ),
            ),
          )

          awaitCondition("snapshot refreshed and update stream reopened at latest sequence") {
            session.snapshot.value?.snapshot?.state?.lastSequence == latestSequence &&
              server.updateStreamCursors.size >= 2 &&
              server.updateStreamCursors.last() == latestSequence
          }
          assertNull(session.failure.value)
        } finally {
          session.close()
        }

        awaitCondition("sockets closed on disposal") {
          server.openUpdateSocketsCount() == 0 && server.openCommentSocketsCount() == 0
        }
      }
    }

  @Test
  fun `closing the session during an outage stops reconnect and edit retry loops cleanly`() =
    runBlocking {
      val designId = "dispose-outage-design"
      LoopbackUiBuilderServer(designId).use { server ->
        val initialSnapshot = server.seedDesign()
        val initialSettings =
          initialSnapshot.snapshot.state.document.toUiBuilderDocument().screenEnvironmentSettings()

        val session = server.openSession()
        val opened = withTimeout(10.seconds) { session.snapshot.filterNotNull().first() }
        awaitCondition("initial update stream connected") {
          server.updateStreamCursors.size == 1 && server.openUpdateSocketsCount() == 1
        }

        // Trigger outage and queue a local edit so both reconnector and submission retry are
        // active.
        server.outage = true
        server.dropUpdateSockets()

        val localDocument = opened.snapshot.state.document.toUiBuilderDocument()
        val reducer = UiBuilderEditorReducer(session.catalog, "local-actor", "local-client")
        val initialState = reducer.initial(localDocument)
        val editedState =
          reducer.reduce(
            initialState,
            UiBuilderEditorEvent.UpdateEnvironment(
              initialSettings.copy(heightDp = initialSettings.heightDp + 5),
            ),
          )
        session.submit(
          assertIs<EditorSubmission.Batch>(reducer.acceptedSubmission(initialState, editedState)),
        )

        val droppedBefore = server.droppedConnections.get()
        awaitCondition("retry loops active during outage") {
          server.droppedConnections.get() >= droppedBefore + 2
        }

        // Dispose while disconnected, then restore server and verify no traffic ever arrives.
        session.close()
        awaitCondition("sockets closed on disposal") {
          server.openUpdateSocketsCount() == 0 && server.openCommentSocketsCount() == 0
        }
        server.outage = false
        delay(50.milliseconds)
        val httpAfterClose = server.httpRequests.get()
        val wsAfterClose = server.updateStreamCursors.size
        delay(150.milliseconds)
        assertEquals(httpAfterClose, server.httpRequests.get(), "no HTTP retries after close")
        assertEquals(
          wsAfterClose,
          server.updateStreamCursors.size,
          "no WebSocket reconnects after close",
        )
      }
    }

  private suspend fun awaitCondition(description: String, condition: () -> Boolean) {
    withTimeout(10.seconds) {
      while (!condition()) {
        delay(15.milliseconds)
      }
    }
  }

  private data class RecordedApply(
    val actorId: String,
    val operationId: String,
    val idempotentReplay: Boolean,
  )

  private class LoopbackUiBuilderServer(val designId: String) : AutoCloseable {
    private val protocolJson = Json {
      classDiscriminator = "type"
      encodeDefaults = false
      explicitNulls = false
      ignoreUnknownKeys = false
    }
    private val offlineCatalog = OfflineCatalog.forSystem(OfflineCatalog.M3.systemId)
    private val catalogText = offlineCatalog.capabilityJson()
    private val catalog = CapabilityCatalogParser.parse(catalogText)
    private val catalogCapability = Json {
      ignoreUnknownKeys = true
    }
      .decodeFromString(CatalogCapabilityV1.serializer(), catalogText)
    private val service =
      LocalUiBuilderService(
        store = LocalDesignStore(InMemoryLocalDesignStorage()),
        catalogs = { listOf(catalogCapability) },
        clock = System::currentTimeMillis,
      )
    private val serviceMutex = Mutex()
    private val serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val executor = Executors.newCachedThreadPool()
    private val running = AtomicBoolean(true)
    private val openUpdateSockets = CopyOnWriteArrayList<WebSocketPeer>()
    private val openCommentSockets = CopyOnWriteArrayList<WebSocketPeer>()

    @Volatile var outage: Boolean = false
    val dropNextApplyResponse = AtomicBoolean(false)
    val droppedConnections = AtomicInteger(0)
    val httpRequests = AtomicInteger(0)
    val updateStreamCursors = CopyOnWriteArrayList<Long?>()
    val recordedApplies = CopyOnWriteArrayList<RecordedApply>()

    val origin: URI = URI("http://127.0.0.1:${serverSocket.localPort}")

    init {
      executor.execute {
        while (running.get()) {
          val socket =
            try {
              serverSocket.accept()
            } catch (_: IOException) {
              break
            }
          executor.execute { handleConnection(socket) }
        }
      }
    }

    suspend fun seedDesign(): SnapshotResponseV1 = serviceMutex.withLock {
      val seed =
        offlineCatalog.seed(
          designId = designId,
          catalogRevision = catalog.benchmark.catalogRevision,
          nativeRuntimeId = catalog.benchmark.nativeRuntimeId,
          templateId = null,
        )
      assertIs<SnapshotResponseV1>(service.create(seed))
    }

    suspend fun applyRemoteEdit(
      actorId: String,
      clientId: String,
      event: UiBuilderEditorEvent,
    ): SnapshotResponseV1 = serviceMutex.withLock {
      val opened =
        assertIs<SnapshotResponseV1>(
          service.execute(ee.schimke.composeai.uibuilder.protocol.OpenDesignRequestV1(designId)),
        )
      val doc = opened.snapshot.state.document.toUiBuilderDocument()
      val reducer = UiBuilderEditorReducer(catalog, actorId, clientId)
      val initial = reducer.initial(doc)
      val edited = reducer.reduce(initial, event)
      val submission = assertIs<EditorSubmission.Batch>(reducer.acceptedSubmission(initial, edited))
      val request =
        ApplyOperationRequestV1(
          submission.toProtocolSubmission(actorId, clientId, doc.revision),
        )
      assertIs<OperationOutcomeResponseV1>(service.execute(request))
      assertIs<SnapshotResponseV1>(
        service.execute(ee.schimke.composeai.uibuilder.protocol.OpenDesignRequestV1(designId)),
      )
    }

    fun openSession(): RemoteUiBuilderSession {
      val serverHttp = RemoteServerHttp(origin).apply { token = "test-token" }
      val connection = RemoteUiBuilderConnection(origin, "ide-actor", "test-token", serverHttp)
      return RemoteUiBuilderSession(
        connection = connection,
        designId = designId,
        catalogSystemId = OfflineCatalog.M3.systemId,
        sleep = { delay(10.milliseconds) },
      )
    }

    fun openUpdateSocketsCount(): Int = openUpdateSockets.size

    fun openCommentSocketsCount(): Int = openCommentSockets.size

    fun dropUpdateSockets() {
      openUpdateSockets.toList().forEach { peer ->
        openUpdateSockets.remove(peer)
        peer.closeAbruptly()
      }
    }

    fun pushUpdate(envelope: DesignUpdateEnvelopeV1) {
      val text = protocolJson.encodeToString(DesignUpdateEnvelopeV1.serializer(), envelope)
      openUpdateSockets.toList().forEach { it.sendText(text) }
    }

    private fun handleConnection(socket: Socket) {
      if (outage) {
        droppedConnections.incrementAndGet()
        runCatching { socket.close() }
        return
      }
      try {
        val input = BufferedInputStream(socket.getInputStream())
        val output = socket.getOutputStream()
        val requestLine = readHttpLine(input) ?: return
        val parts = requestLine.split(' ')
        if (parts.size < 2) return
        val method = parts[0]
        val target = parts[1]
        val headers = mutableMapOf<String, String>()
        while (true) {
          val line = readHttpLine(input) ?: return
          if (line.isEmpty()) break
          val colon = line.indexOf(':')
          if (colon > 0) {
            headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
          }
        }

        if (headers["upgrade"]?.equals("websocket", ignoreCase = true) == true) {
          handleWebSocket(socket, input, output, target, headers)
          return
        }

        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        val bodyBytes = ByteArray(contentLength)
        var read = 0
        while (read < contentLength) {
          val count = input.read(bodyBytes, read, contentLength - read)
          if (count < 0) break
          read += count
        }
        val body = bodyBytes.decodeToString()
        httpRequests.incrementAndGet()

        when {
          method == "POST" && target == "/api/ui-builder/v1/requests" -> {
            val envelope = protocolJson.decodeFromString(HttpRequestEnvelopeV1.serializer(), body)
            val response = runBlocking {
              serviceMutex.withLock { service.execute(envelope.request) }
            }
            val request = envelope.request
            if (request is ApplyOperationRequestV1 && response is OperationOutcomeResponseV1) {
              val accepted = response.outcome as? AcceptedOutcomeV1
              recordedApplies +=
                RecordedApply(
                  actorId = envelope.actorId,
                  operationId = request.submission.operationId(),
                  idempotentReplay = accepted?.idempotentReplay == true,
                )
              if (dropNextApplyResponse.compareAndSet(true, false)) {
                // Simulate a dropped HTTP response after server-side commit.
                socket.close()
                return
              }
            }
            val encoded =
              protocolJson.encodeToString(
                HttpResponseEnvelopeV1.serializer(),
                HttpResponseEnvelopeV1(requestId = envelope.requestId, response = response),
              )
            writeHttpResponse(output, 200, encoded)
          }
          method == "GET" && target == "/api/ui-builder/v1/designs/$designId/comments" -> {
            writeHttpResponse(output, 200, """{"sequence":0,"threads":[]}""")
          }
          else -> {
            writeHttpResponse(output, 404, """{"message":"not found: $target"}""")
          }
        }
      } catch (_: IOException) {
        // Closed or aborted connection.
      } finally {
        if (
          !socket.isClosed &&
            openUpdateSockets.none { it.socket === socket } &&
            openCommentSockets.none { it.socket === socket }
        ) {
          runCatching { socket.close() }
        }
      }
    }

    private fun handleWebSocket(
      socket: Socket,
      input: BufferedInputStream,
      output: OutputStream,
      target: String,
      headers: Map<String, String>,
    ) {
      val wsKey = headers["sec-websocket-key"] ?: return
      val accept =
        Base64.getEncoder()
          .encodeToString(
            MessageDigest.getInstance("SHA-1")
              .digest((wsKey + WS_GUID).toByteArray(Charsets.US_ASCII)),
          )
      val handshake =
        "HTTP/1.1 101 Switching Protocols\r\n" +
          "Upgrade: websocket\r\n" +
          "Connection: Upgrade\r\n" +
          "Sec-WebSocket-Accept: $accept\r\n\r\n"
      output.write(handshake.toByteArray(Charsets.US_ASCII))
      output.flush()

      val peer = WebSocketPeer(socket, output)
      val isUpdates = target.startsWith("/api/ui-builder/v1/designs/$designId/updates")
      val bucket = if (isUpdates) openUpdateSockets else openCommentSockets
      if (isUpdates) {
        val afterSequence =
          target
            .substringAfter('?', "")
            .split('&')
            .firstOrNull { it.startsWith("afterSequence=") }
            ?.substringAfter('=')
            ?.toLongOrNull()
        updateStreamCursors += afterSequence
      }
      bucket += peer
      try {
        peer.readUntilClosed(input)
      } finally {
        bucket.remove(peer)
        runCatching { socket.close() }
      }
    }

    private fun writeHttpResponse(output: OutputStream, status: Int, body: String) {
      val bytes = body.toByteArray(Charsets.UTF_8)
      val statusText = if (status == 200) "OK" else "Not Found"
      val header =
        "HTTP/1.1 $status $statusText\r\n" +
          "Content-Type: application/json\r\n" +
          "Content-Length: ${bytes.size}\r\n" +
          "Connection: close\r\n\r\n"
      output.write(header.toByteArray(Charsets.US_ASCII))
      output.write(bytes)
      output.flush()
    }

    private fun readHttpLine(input: BufferedInputStream): String? {
      val out = ByteArrayOutputStream()
      while (true) {
        val b = input.read()
        if (b == -1) return if (out.size() == 0) null else out.toString(Charsets.US_ASCII)
        if (b == '\n'.code) {
          val bytes = out.toByteArray()
          val end =
            if (bytes.isNotEmpty() && bytes[bytes.lastIndex] == '\r'.code.toByte()) bytes.size - 1
            else bytes.size
          return String(bytes, 0, end, Charsets.US_ASCII)
        }
        out.write(b)
      }
    }

    override fun close() {
      running.set(false)
      openUpdateSockets.forEach { it.closeAbruptly() }
      openUpdateSockets.clear()
      openCommentSockets.forEach { it.closeAbruptly() }
      openCommentSockets.clear()
      runCatching { serverSocket.close() }
      executor.shutdownNow()
    }
  }

  private class WebSocketPeer(val socket: Socket, private val output: OutputStream) {
    private val writeLock = Any()

    fun sendText(text: String) {
      sendFrame(opcode = 0x1, payload = text.toByteArray(Charsets.UTF_8))
    }

    fun closeAbruptly() {
      runCatching { socket.close() }
    }

    fun readUntilClosed(input: BufferedInputStream) {
      while (true) {
        val first = input.read()
        if (first == -1) return
        val second = input.read()
        if (second == -1) return
        val opcode = first and 0x0F
        val masked = (second and 0x80) != 0
        var length = (second and 0x7F).toLong()
        if (length == 126L) {
          val hi = input.read()
          val lo = input.read()
          if (hi == -1 || lo == -1) return
          length = ((hi shl 8) or lo).toLong()
        } else if (length == 127L) {
          length = 0L
          repeat(8) {
            val b = input.read()
            if (b == -1) return
            length = (length shl 8) or b.toLong()
          }
        }
        val mask = ByteArray(4)
        if (masked) {
          if (!readExact(input, mask)) return
        }
        val payload = ByteArray(length.toInt())
        if (!readExact(input, payload)) return
        if (masked) {
          for (i in payload.indices) {
            payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
          }
        }
        when (opcode) {
          0x8 -> {
            runCatching { sendFrame(opcode = 0x8, payload = ByteArray(0)) }
            return
          }
          0x9 -> runCatching { sendFrame(opcode = 0xA, payload = payload) }
        }
      }
    }

    private fun sendFrame(opcode: Int, payload: ByteArray) {
      synchronized(writeLock) {
        output.write(0x80 or opcode)
        when {
          payload.size < 126 -> output.write(payload.size)
          payload.size <= 0xFFFF -> {
            output.write(126)
            output.write((payload.size ushr 8) and 0xFF)
            output.write(payload.size and 0xFF)
          }
          else -> {
            output.write(127)
            val len = payload.size.toLong()
            for (shift in 56 downTo 0 step 8) {
              output.write(((len ushr shift) and 0xFF).toInt())
            }
          }
        }
        output.write(payload)
        output.flush()
      }
    }

    private fun readExact(input: BufferedInputStream, target: ByteArray): Boolean {
      var offset = 0
      while (offset < target.size) {
        val count = input.read(target, offset, target.size - offset)
        if (count < 0) return false
        offset += count
      }
      return true
    }
  }
}

private fun DesignSubmissionV1.operationId(): String =
  when (this) {
    is DesignCommandV1 -> operationId
    is UndoCommandV1 -> operationId
    is RedoCommandV1 -> operationId
  }

private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
