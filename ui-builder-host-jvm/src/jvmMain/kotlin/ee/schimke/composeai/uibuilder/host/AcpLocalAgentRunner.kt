package ee.schimke.composeai.uibuilder.host

import java.io.BufferedInputStream
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStreamWriter
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Local harnesses that speak the Agent Client Protocol (ACP) over stdio JSON-RPC 2.0.
 *
 * Each entry names only a trusted executable and fixed arguments; prompts and session ids are sent
 * over JSON-RPC on stdin, never in argv.
 */
internal enum class AcpHarness(
  val id: String,
  val label: String,
  val executableName: String,
  val args: List<String>,
  val loginEnvKeys: Set<String>,
  val setupUrl: String,
) {
  CodexAcp(
    id = "codex-acp",
    label = "Codex (ACP)",
    executableName = "codex-acp",
    args = emptyList(),
    loginEnvKeys = setOf("CODEX_HOME", "OPENAI_API_KEY"),
    setupUrl = "https://github.com/agentclientprotocol/codex-acp",
  ),
  ClaudeAcp(
    id = "claude-code-acp",
    label = "Claude Code (ACP)",
    executableName = "claude-code-acp",
    args = emptyList(),
    loginEnvKeys =
      setOf(
        "CLAUDE_CONFIG_DIR",
        "ANTHROPIC_API_KEY",
        "ANTHROPIC_AUTH_TOKEN",
        "CLAUDE_CODE_OAUTH_TOKEN",
      ),
    setupUrl = "https://agentclientprotocol.com/get-started/agents",
  ),
  OpenCodeAcp(
    id = "opencode-acp",
    label = "OpenCode (ACP)",
    executableName = "opencode",
    args = listOf("acp"),
    loginEnvKeys = emptySet(),
    setupUrl = "https://opencode.ai/docs/cli/acp/",
  );

  fun command(executable: Path): List<String> {
    require(executable.isAbsolute)
    return listOf(executable.toString()) + args
  }
}

internal fun validateAcpSessionId(id: String) {
  require(id.matches(Regex("[A-Za-z0-9._:-]{1,128}")) && !id.startsWith("-")) {
    "Invalid ACP session id"
  }
}

/** Absolute executable paths only; never launch a shell or consult the design's directory. */
internal fun discoverAcpHarnesses(
  path: String = System.getenv("PATH").orEmpty(),
  home: Path = Path.of(System.getProperty("user.home")),
  windows: Boolean = System.getProperty("os.name").startsWith("Windows"),
): Map<AcpHarness, Path> {
  val directories =
    path
      .split(java.io.File.pathSeparator)
      .filter { it.isNotBlank() }
      .mapNotNull { runCatching { Path.of(it) }.getOrNull() }
      .filter { it.isAbsolute } +
      listOf(
        home.resolve(".local/bin"),
        home.resolve(".cargo/bin"),
        home.resolve(".opencode/bin"),
        Path.of("/opt/homebrew/bin"),
        Path.of("/usr/local/bin"),
      )
  return AcpHarness.entries
    .mapNotNull { harness ->
      directories
        .asSequence()
        .map { it.resolve(harness.executableName + if (windows) ".exe" else "") }
        .firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }
        ?.let { harness to it.toAbsolutePath().normalize() }
    }
    .toMap()
}

/** Same restricted allowlist as native CLI harnesses: only runtime, network, and harness login. */
internal fun acpAgentEnvironment(
  environment: Map<String, String>,
  harness: AcpHarness,
): Map<String, String> {
  val base =
    setOf(
      "PATH",
      "HOME",
      "USER",
      "LOGNAME",
      "USERPROFILE",
      "APPDATA",
      "LOCALAPPDATA",
      "SYSTEMROOT",
      "WINDIR",
      "TEMP",
      "TMP",
      "TMPDIR",
      "LANG",
      "XDG_CONFIG_HOME",
      "XDG_DATA_HOME",
      "XDG_STATE_HOME",
      "XDG_RUNTIME_DIR",
      "DBUS_SESSION_BUS_ADDRESS",
      "HTTP_PROXY",
      "HTTPS_PROXY",
      "ALL_PROXY",
      "NO_PROXY",
      "SSL_CERT_FILE",
      "SSL_CERT_DIR",
      "NODE_EXTRA_CA_CERTS",
    )
  return environment.filterKeys {
    it.uppercase() in base + harness.loginEnvKeys || it.startsWith("LC_")
  }
}

/**
 * Runs a single private-advice turn against a local Agent Client Protocol (ACP) subprocess over
 * newline-delimited JSON-RPC 2.0 on stdio.
 *
 * Security boundary: advertises empty `clientCapabilities` (`{}`), cancels every incoming
 * `session/request_permission` request, and refuses every other agent-initiated RPC (filesystem,
 * terminal, and elicitation requests) with JSON-RPC `-32601`.
 */
internal class AcpLocalAgentRunner(private val timeoutMillis: Long = 120_000) {
  suspend fun run(
    harness: AcpHarness,
    executable: Path,
    directory: Path,
    prompt: String,
    sessionId: String?,
  ): LocalAgentAnswer = run(harness, executable, directory, sessionId) { prompt }

  /**
   * [promptFor] receives `true` only when [sessionId] was actually loaded via `session/load`; when
   * starting or falling back to a fresh `session/new`, it receives `false` so the caller can supply
   * the full design snapshot and bounded conversation history.
   */
  suspend fun run(
    harness: AcpHarness,
    executable: Path,
    directory: Path,
    sessionId: String?,
    promptFor: (resumed: Boolean) -> String,
  ): LocalAgentAnswer =
    withTimeout(timeoutMillis) {
      withContext(Dispatchers.IO) {
        sessionId?.let { validateAcpSessionId(it) }
        Files.createDirectories(directory)
        val workspacePath = directory.toAbsolutePath().normalize().toString()
        val builder = ProcessBuilder(harness.command(executable)).directory(directory.toFile())
        val environment = acpAgentEnvironment(builder.environment(), harness)
        builder.environment().clear()
        builder.environment().putAll(environment)
        if (!System.getProperty("os.name").startsWith("Windows")) {
          builder.environment()["PATH"] =
            (environment["PATH"].orEmpty().split(java.io.File.pathSeparator) +
                listOf("/opt/homebrew/bin", "/usr/local/bin"))
              .filter { it.isNotBlank() }
              .distinct()
              .joinToString(java.io.File.pathSeparator)
        }
        if (harness == AcpHarness.OpenCodeAcp) {
          val config = directory.resolve("config").toAbsolutePath()
          Files.createDirectories(config)
          builder
            .environment()
            .putAll(
              mapOf(
                "XDG_CONFIG_HOME" to config.toString(),
                "OPENCODE_CONFIG_DIR" to config.resolve("opencode").toString(),
                "OPENCODE_DISABLE_PROJECT_CONFIG" to "true",
                "OPENCODE_DISABLE_AUTOUPDATE" to "true",
                "OPENCODE_PERMISSION" to "{\"*\":\"deny\"}",
                "OPENCODE_CONFIG_CONTENT" to
                  """{"autoupdate":false,"share":"disabled","permission":{"*":"deny"}}""",
              ),
            )
        }
        val process = builder.start()
        val activeSessionId = AtomicReference<String?>(null)
        val writerLock = ReentrantLock()
        val writer = BufferedWriter(OutputStreamWriter(process.outputStream, Charsets.UTF_8))
        val input = BufferedInputStream(process.inputStream)
        try {
          coroutineScope {
            val watcher =
              async(start = CoroutineStart.UNDISPATCHED) {
                suspendCancellableCoroutine<Unit> { continuation ->
                  continuation.invokeOnCancellation {
                    // Best-effort session/cancel without ever blocking killProcessTree on a
                    // stalled stdin pipe or contended writer lock.
                    val cancelId = activeSessionId.get()
                    if (cancelId != null) {
                      val cancelThread =
                        thread(isDaemon = true, name = "acp-session-cancel") {
                          if (writerLock.tryLock()) {
                            try {
                              runCatching {
                                sendMessageLocked(
                                  writer,
                                  buildJsonObject {
                                    put("jsonrpc", "2.0")
                                    put("method", "session/cancel")
                                    putJsonObject("params") { put("sessionId", cancelId) }
                                  },
                                )
                              }
                            } finally {
                              writerLock.unlock()
                            }
                          }
                        }
                      runCatching { cancelThread.join(CANCEL_WRITE_GRACE_MS) }
                    }
                    killProcessTree(process)
                  }
                  process.onExit().thenAccept {
                    if (continuation.isActive) continuation.resume(Unit)
                  }
                }
              }
            val stderrDrain = async(Dispatchers.IO) { drainBounded(process.errorStream) }
            try {
              var nextId = 1
              val byteBudget = ByteBudget(MAX_OUTPUT_BYTES)

              // 1. Initialize and negotiate protocol version + capabilities.
              val initId = nextId++
              sendMessage(
                writerLock,
                writer,
                buildJsonObject {
                  put("jsonrpc", "2.0")
                  put("id", initId)
                  put("method", "initialize")
                  putJsonObject("params") {
                    put("protocolVersion", 1)
                    putJsonObject("clientCapabilities") {}
                    putJsonObject("clientInfo") {
                      put("name", "compose-ui-builder")
                      put("version", "1")
                    }
                  }
                },
              )
              val initResponse = awaitResponse(input, writerLock, writer, initId, byteBudget)
              require(initResponse["error"] == null) { "ACP initialize failed" }
              val initResult =
                initResponse["result"]?.jsonObject ?: error("ACP initialize missing result")
              val canLoadSession =
                initResult["agentCapabilities"]
                  ?.jsonObject
                  ?.get("loadSession")
                  ?.jsonPrimitive
                  ?.booleanOrNull == true

              // 2. Resume previous session when supported, otherwise create a fresh session.
              var resolvedSessionId: String? = null
              var resumed = false
              if (sessionId != null && canLoadSession) {
                val loadId = nextId++
                sendMessage(
                  writerLock,
                  writer,
                  buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", loadId)
                    put("method", "session/load")
                    putJsonObject("params") {
                      put("sessionId", sessionId)
                      put("cwd", workspacePath)
                      put("mcpServers", buildJsonArray {})
                    }
                  },
                )
                val loadResponse = awaitResponse(input, writerLock, writer, loadId, byteBudget)
                if (loadResponse["error"] == null) {
                  resolvedSessionId = sessionId
                  resumed = true
                }
              }
              if (resolvedSessionId == null) {
                val newId = nextId++
                sendMessage(
                  writerLock,
                  writer,
                  buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", newId)
                    put("method", "session/new")
                    putJsonObject("params") {
                      put("cwd", workspacePath)
                      put("mcpServers", buildJsonArray {})
                    }
                  },
                )
                val newResponse = awaitResponse(input, writerLock, writer, newId, byteBudget)
                require(newResponse["error"] == null) { "ACP session/new failed" }
                val created =
                  newResponse["result"]?.jsonObject?.get("sessionId")?.jsonPrimitive?.contentOrNull
                    ?: error("ACP session/new returned no sessionId")
                validateAcpSessionId(created)
                resolvedSessionId = created
              }
              activeSessionId.set(resolvedSessionId)

              // 3. Build the turn prompt based on whether resumption actually succeeded, then run.
              val turnPrompt = promptFor(resumed)
              val promptId = nextId++
              val reply = StringBuilder()
              sendMessage(
                writerLock,
                writer,
                buildJsonObject {
                  put("jsonrpc", "2.0")
                  put("id", promptId)
                  put("method", "session/prompt")
                  putJsonObject("params") {
                    put("sessionId", resolvedSessionId)
                    put(
                      "prompt",
                      buildJsonArray {
                        add(
                          buildJsonObject {
                            put("type", "text")
                            put("text", turnPrompt)
                          },
                        )
                      },
                    )
                  }
                },
              )
              val promptResponse =
                awaitResponse(input, writerLock, writer, promptId, byteBudget) { notification ->
                  if (notification["method"]?.jsonPrimitive?.contentOrNull == "session/update") {
                    applySessionUpdate(notification["params"]?.jsonObject, resolvedSessionId, reply)
                  }
                }
              require(promptResponse["error"] == null) { "ACP session/prompt failed" }
              val stopReason =
                promptResponse["result"]
                  ?.jsonObject
                  ?.get("stopReason")
                  ?.jsonPrimitive
                  ?.contentOrNull
              require(stopReason != "cancelled" && stopReason != "refusal") {
                "ACP turn did not complete ($stopReason)"
              }
              val answer = reply.toString().trim()
              require(answer.isNotEmpty()) { "Local ACP agent returned no answer" }
              ensureActive()
              LocalAgentAnswer(answer, resolvedSessionId)
            } catch (io: java.io.IOException) {
              ensureActive()
              throw io
            } finally {
              watcher.cancel()
              stderrDrain.cancel()
            }
          }
        } finally {
          killProcessTree(process)
          runCatching { process.outputStream.close() }
          runCatching { input.close() }
          runCatching { process.errorStream.close() }
        }
      }
    }

  private fun awaitResponse(
    input: InputStream,
    writerLock: ReentrantLock,
    writer: BufferedWriter,
    expectedId: Int,
    byteBudget: ByteBudget,
    onNotification: (JsonObject) -> Unit = {},
  ): JsonObject {
    while (true) {
      val line = readLineBounded(input, byteBudget) ?: error("ACP agent exited before answering")
      if (line.isBlank()) continue
      val message = acpJson.parseToJsonElement(line).jsonObject
      val idElement = message["id"]
      val method = message["method"]?.jsonPrimitive?.contentOrNull
      when {
        // Response to one of our requests.
        idElement != null && method == null -> {
          if (idElement.jsonPrimitive.intOrNull == expectedId) return message
        }
        // Incoming request from the agent: refuse all permissions and client capabilities.
        idElement != null && method != null ->
          handleAgentRequest(writerLock, writer, idElement, method)
        // Notification from the agent (e.g. session/update).
        method != null -> onNotification(message)
      }
    }
  }

  /**
   * Reads a single UTF-8 line from [input], enforcing [byteBudget] incrementally before buffering
   * each byte so an oversized line without a newline can never exhaust heap memory.
   */
  private fun readLineBounded(input: InputStream, byteBudget: ByteBudget): String? {
    val lineBytes = ByteArrayOutputStream()
    var anyByte = false
    while (true) {
      val b = input.read()
      if (b < 0) return if (anyByte) lineBytes.toString(Charsets.UTF_8) else null
      anyByte = true
      byteBudget.consume(1)
      if (b == '\n'.code) break
      if (b != '\r'.code) lineBytes.write(b)
    }
    return lineBytes.toString(Charsets.UTF_8)
  }

  private fun handleAgentRequest(
    writerLock: ReentrantLock,
    writer: BufferedWriter,
    id: JsonElement,
    method: String,
  ) {
    val response =
      if (method == "session/request_permission") {
        buildJsonObject {
          put("jsonrpc", "2.0")
          put("id", id)
          putJsonObject("result") { putJsonObject("outcome") { put("outcome", "cancelled") } }
        }
      } else {
        buildJsonObject {
          put("jsonrpc", "2.0")
          put("id", id)
          putJsonObject("error") {
            put("code", -32601)
            put("message", "Method not supported by read-only UI Builder client")
          }
        }
      }
    sendMessage(writerLock, writer, response)
  }

  private fun applySessionUpdate(
    params: JsonObject?,
    expectedSessionId: String,
    reply: StringBuilder,
  ) {
    if (params == null) return
    val updateSessionId = params["sessionId"]?.jsonPrimitive?.contentOrNull
    if (updateSessionId != null && updateSessionId != expectedSessionId) return
    val update = params["update"]?.jsonObject ?: return
    when (update["sessionUpdate"]?.jsonPrimitive?.contentOrNull) {
      "agent_message_chunk" -> {
        val text = extractTextContent(update["content"]) ?: return
        reply.append(text)
      }
      "agent_message" -> {
        val content = update["content"] as? JsonArray ?: return
        val fullText = content.mapNotNull { extractTextContent(it) }.joinToString("")
        reply.clear()
        reply.append(fullText)
      }
    }
  }

  private fun extractTextContent(element: JsonElement?): String? {
    val obj = element as? JsonObject ?: return null
    if (obj["type"]?.jsonPrimitive?.contentOrNull != "text") return null
    return obj["text"]?.jsonPrimitive?.contentOrNull
  }

  private fun sendMessage(
    writerLock: ReentrantLock,
    writer: BufferedWriter,
    message: JsonObject,
  ) {
    writerLock.withLock { sendMessageLocked(writer, message) }
  }

  private fun sendMessageLocked(writer: BufferedWriter, message: JsonObject) {
    writer.write(message.toString())
    writer.newLine()
    writer.flush()
  }

  private fun drainBounded(input: InputStream) {
    val buffer = ByteArray(4096)
    var total = 0
    runCatching {
      while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        total += count
        if (total > MAX_OUTPUT_BYTES) break
      }
    }
  }

  private fun killProcessTree(process: Process) {
    runCatching {
      process.descendants().use { children ->
        val descendants = children.toList().asReversed()
        descendants.forEach { it.destroyForcibly() }
        if (descendants.isNotEmpty())
          process.waitFor(200, java.util.concurrent.TimeUnit.MILLISECONDS)
      }
    }
    process.destroyForcibly()
  }

  private class ByteBudget(private val maxBytes: Int) {
    private var used = 0

    fun consume(bytes: Int) {
      used += bytes
      require(used <= maxBytes) { "Local ACP agent output too large" }
    }
  }

  private companion object {
    const val MAX_OUTPUT_BYTES = 1_000_000
    const val CANCEL_WRITE_GRACE_MS = 50L
    val acpJson = Json { ignoreUnknownKeys = true }
  }
}
