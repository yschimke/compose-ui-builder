package ee.schimke.composeai.uibuilder.host

import de.infix.testBalloon.framework.core.TestConfig
import de.infix.testBalloon.framework.core.testScope
import de.infix.testBalloon.framework.core.testSuite
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*
import kotlinx.coroutines.*

val AcpLocalAgentRunnerTest by
  testSuite(testConfig = TestConfig.testScope(isEnabled = false)) {
    test("handshake streams text chunks, ignores reasoning, and refuses permissions and fs calls") {
      if (System.getProperty("os.name").startsWith("Windows")) return@test
      val directory = Files.createTempDirectory("acp-runner")
      try {
        val executable =
          fixture(
            directory,
            """
while IFS= read -r line; do
  printf '%s\n' "${'$'}line" >> transcript.jsonl
  case "${'$'}line" in
    *'"method":"initialize"'*)
      printf '%s\n' '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1,"agentCapabilities":{"loadSession":false}}}'
      ;;
    *'"method":"session/new"'*)
      printf '%s\n' '{"jsonrpc":"2.0","id":2,"result":{"sessionId":"acp_sess_01"}}'
      ;;
    *'"method":"session/prompt"'*)
      printf '%s\n' '{"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"acp_sess_01","update":{"sessionUpdate":"agent_thought_chunk","content":{"type":"text","text":"Hidden thought"}}}}'
      printf '%s\n' '{"jsonrpc":"2.0","id":90,"method":"session/request_permission","params":{"sessionId":"acp_sess_01"}}'
      IFS= read -r perm_reply
      printf '%s\n' "${'$'}perm_reply" > permission_reply.json
      printf '%s\n' '{"jsonrpc":"2.0","id":91,"method":"fs/write_text_file","params":{"path":"x"}}'
      IFS= read -r fs_reply
      printf '%s\n' "${'$'}fs_reply" > fs_reply.json
      printf '%s\n' '{"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"acp_sess_01","update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"Hello "}}}}'
      printf '%s\n' '{"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"acp_sess_01","update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"design!"}}}}'
      printf '%s\n' '{"jsonrpc":"2.0","id":3,"result":{"stopReason":"end_turn"}}'
      exit 0
      ;;
  esac
done
""",
          )
        val answer =
          AcpLocalAgentRunner()
            .run(AcpHarness.CodexAcp, executable, directory, "Review my button", null)
        assertEquals(LocalAgentAnswer("Hello design!", "acp_sess_01"), answer)
        val permReply = Files.readString(directory.resolve("permission_reply.json"))
        assertTrue(permReply.contains("\"id\":90"))
        assertTrue(permReply.contains("\"outcome\":\"cancelled\""))
        val fsReply = Files.readString(directory.resolve("fs_reply.json"))
        assertTrue(fsReply.contains("\"id\":91"))
        assertTrue(fsReply.contains("-32601"))
        val transcript = Files.readString(directory.resolve("transcript.jsonl"))
        assertTrue(transcript.contains("\"clientCapabilities\":{}"))
        assertTrue(transcript.contains("Review my button"))
      } finally {
        directory.toFile().deleteRecursively()
      }
    }

    test("resumes with session load when supported and ignores replayed history") {
      if (System.getProperty("os.name").startsWith("Windows")) return@test
      val directory = Files.createTempDirectory("acp-resume")
      try {
        val executable =
          fixture(
            directory,
            """
while IFS= read -r line; do
  printf '%s\n' "${'$'}line" >> transcript.jsonl
  case "${'$'}line" in
    *'"method":"initialize"'*)
      printf '%s\n' '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1,"agentCapabilities":{"loadSession":true}}}'
      ;;
    *'"method":"session/load"'*)
      printf '%s\n' '{"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"acp_prev_1","update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"Old replayed reply"}}}}'
      printf '%s\n' '{"jsonrpc":"2.0","id":2,"result":{}}'
      ;;
    *'"method":"session/prompt"'*)
      printf '%s\n' '{"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"acp_prev_1","update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"Fresh follow-up"}}}}'
      printf '%s\n' '{"jsonrpc":"2.0","id":3,"result":{"stopReason":"end_turn"}}'
      exit 0
      ;;
  esac
done
""",
          )
        val answer =
          AcpLocalAgentRunner()
            .run(AcpHarness.ClaudeAcp, executable, directory, "Follow up", "acp_prev_1")
        assertEquals(LocalAgentAnswer("Fresh follow-up", "acp_prev_1"), answer)
        val transcript = Files.readString(directory.resolve("transcript.jsonl"))
        assertTrue(transcript.contains("\"method\":\"session/load\""))
        assertTrue(transcript.contains("\"sessionId\":\"acp_prev_1\""))
        assertFalse(transcript.contains("\"method\":\"session/new\""))
      } finally {
        directory.toFile().deleteRecursively()
      }
    }

    test("falls back to session new when session load fails") {
      if (System.getProperty("os.name").startsWith("Windows")) return@test
      val directory = Files.createTempDirectory("acp-fallback")
      try {
        val executable =
          fixture(
            directory,
            """
while IFS= read -r line; do
  case "${'$'}line" in
    *'"method":"initialize"'*)
      printf '%s\n' '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1,"agentCapabilities":{"loadSession":true}}}'
      ;;
    *'"method":"session/load"'*)
      printf '%s\n' '{"jsonrpc":"2.0","id":2,"error":{"code":-32000,"message":"not found"}}'
      ;;
    *'"method":"session/new"'*)
      printf '%s\n' '{"jsonrpc":"2.0","id":3,"result":{"sessionId":"acp_fresh_2"}}'
      ;;
    *'"method":"session/prompt"'*)
      printf '%s\n' '{"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"acp_fresh_2","update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"Recovered"}}}}'
      printf '%s\n' '{"jsonrpc":"2.0","id":4,"result":{"stopReason":"end_turn"}}'
      exit 0
      ;;
  esac
done
""",
          )
        val answer =
          AcpLocalAgentRunner()
            .run(AcpHarness.OpenCodeAcp, executable, directory, "Hi", "acp_stale")
        assertEquals(LocalAgentAnswer("Recovered", "acp_fresh_2"), answer)
      } finally {
        directory.toFile().deleteRecursively()
      }
    }

    test("rejects refusal stop reasons and invalid session ids and filters environment") {
      assertFailsWith<IllegalArgumentException> { validateAcpSessionId("--flag") }
      assertFailsWith<IllegalArgumentException> { validateAcpSessionId("bad space") }
      assertTrue(
        acpAgentEnvironment(
          mapOf(
            "GITHUB_TOKEN" to "secret",
            "OPENAI_API_KEY" to "ok-codex",
            "ANTHROPIC_API_KEY" to "no-codex",
          ),
          AcpHarness.CodexAcp,
        ) == mapOf("OPENAI_API_KEY" to "ok-codex"),
      )
      if (System.getProperty("os.name").startsWith("Windows")) return@test
      val directory = Files.createTempDirectory("acp-refusal")
      try {
        val executable =
          fixture(
            directory,
            """
while IFS= read -r line; do
  case "${'$'}line" in
    *'"method":"initialize"'*)
      printf '%s\n' '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1}}'
      ;;
    *'"method":"session/new"'*)
      printf '%s\n' '{"jsonrpc":"2.0","id":2,"result":{"sessionId":"acp_refused"}}'
      ;;
    *'"method":"session/prompt"'*)
      printf '%s\n' '{"jsonrpc":"2.0","id":3,"result":{"stopReason":"refusal"}}'
      exit 0
      ;;
  esac
done
""",
          )
        assertFails {
          AcpLocalAgentRunner().run(AcpHarness.CodexAcp, executable, directory, "Hi", null)
        }
      } finally {
        directory.toFile().deleteRecursively()
      }
    }

    test("JvmLocalAgentHost exposes discovered ACP harnesses and persists ACP session resume") {
      runBlocking {
        if (System.getProperty("os.name").startsWith("Windows")) return@runBlocking
        val directory = Files.createTempDirectory("acp-host")
        try {
          val cli =
            fixture(
              directory,
              """
while IFS= read -r line; do
  printf '%s\n' "${'$'}line" >> transcript.jsonl
  case "${'$'}line" in
    *'"method":"initialize"'*)
      printf '%s\n' '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1,"agentCapabilities":{"loadSession":true}}}'
      ;;
    *'"method":"session/new"'*)
      printf '%s\n' '{"jsonrpc":"2.0","id":2,"result":{"sessionId":"acp_host_1"}}'
      ;;
    *'"method":"session/load"'*)
      printf '%s\n' '{"jsonrpc":"2.0","id":2,"result":{}}'
      ;;
    *'"method":"session/prompt"'*)
      printf '%s\n' '{"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"acp_host_1","update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"ACP reply"}}}}'
      printf '%s\n' '{"jsonrpc":"2.0","id":3,"result":{"stopReason":"end_turn"}}'
      exit 0
      ;;
  esac
done
""",
            )
          val storage = directory.resolve("history")
          fun host() =
            JvmLocalAgentHost(
              storageRoot = storage,
              actorId = "viewer",
              scope = this,
              monitoringAvailable = false,
              context = { "Latest snapshot" },
              discover = { emptyMap() },
              discoverAcp = { mapOf(AcpHarness.CodexAcp to cli) },
            )
          val first = host()
          assertTrue(first.harnesses.any { it.id == "codex-acp" && it.installed })
          assertEquals("codex-acp", first.selected)
          first.conversation.send("Review")
          withTimeout(5_000) { while (first.conversation.busy) delay(10) }
          assertEquals("ACP reply", first.conversation.session.messages.last().content)
          first.close()

          val reopened = host()
          reopened.conversation.send("Follow up")
          withTimeout(5_000) { while (reopened.conversation.busy) delay(10) }
          val transcript = Files.readString(storage.resolve("codex-acp/workspace/transcript.jsonl"))
          assertTrue(transcript.contains("\"method\":\"session/load\""))
          assertTrue(transcript.contains("\"sessionId\":\"acp_host_1\""))
          reopened.close()
        } finally {
          directory.toFile().deleteRecursively()
        }
      }
    }

    test("rebuilds full snapshot and conversation history when ACP cannot resume saved session") {
      runBlocking {
        if (System.getProperty("os.name").startsWith("Windows")) return@runBlocking
        val directory = Files.createTempDirectory("acp-fallback-prompt")
        try {
          val cli =
            fixture(
              directory,
              """
while IFS= read -r line; do
  printf '%s\n' "${'$'}line" >> transcript.jsonl
  case "${'$'}line" in
    *'"method":"initialize"'*)
      printf '%s\n' '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1,"agentCapabilities":{"loadSession":false}}}'
      ;;
    *'"method":"session/new"'*)
      printf '%s\n' '{"jsonrpc":"2.0","id":2,"result":{"sessionId":"acp_fresh_9"}}'
      ;;
    *'"method":"session/prompt"'*)
      printf '%s\n' '{"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"acp_fresh_9","update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"First reply"}}}}'
      printf '%s\n' '{"jsonrpc":"2.0","id":3,"result":{"stopReason":"end_turn"}}'
      exit 0
      ;;
  esac
done
""",
            )
          val storage = directory.resolve("history")
          fun host() =
            JvmLocalAgentHost(
              storageRoot = storage,
              actorId = "viewer",
              scope = this,
              monitoringAvailable = false,
              context = { "UNIQUE_DESIGN_SNAPSHOT_CONTENT" },
              discover = { emptyMap() },
              discoverAcp = { mapOf(AcpHarness.CodexAcp to cli) },
            )
          val first = host()
          first.conversation.send("Initial question")
          withTimeout(5_000) { while (first.conversation.busy) delay(10) }
          first.close()

          val transcriptPath = storage.resolve("codex-acp/workspace/transcript.jsonl")
          Files.deleteIfExists(transcriptPath)

          val reopened = host()
          reopened.conversation.send("Second question")
          withTimeout(5_000) { while (reopened.conversation.busy) delay(10) }
          val transcript = Files.readString(transcriptPath)
          assertTrue(transcript.contains("UNIQUE_DESIGN_SNAPSHOT_CONTENT"), transcript)
          assertTrue(transcript.contains("Initial question"), transcript)
          assertTrue(transcript.contains("Second question"), transcript)
          reopened.close()
        } finally {
          directory.toFile().deleteRecursively()
        }
      }
    }

    test("enforces stdout byte budget before buffering an oversized newline-less line") {
      if (System.getProperty("os.name").startsWith("Windows")) return@test
      val directory = Files.createTempDirectory("acp-oversized")
      try {
        val executable =
          fixture(
            directory,
            """
IFS= read -r _
dd if=/dev/zero bs=4096 count=300 2>/dev/null | tr '\0' 'a'
""",
          )
        val failure =
          assertFailsWith<IllegalArgumentException> {
            AcpLocalAgentRunner(timeoutMillis = 10_000)
              .run(AcpHarness.CodexAcp, executable, directory, "Hi", null)
          }
        assertTrue(failure.message.orEmpty().contains("too large"))
      } finally {
        directory.toFile().deleteRecursively()
      }
    }

    test("cancellation terminates subprocess even when stdin stops reading during a large prompt") {
      if (System.getProperty("os.name").startsWith("Windows")) return@test
      val directory = Files.createTempDirectory("acp-cancel-stall")
      try {
        val executable =
          fixture(
            directory,
            """
IFS= read -r _
printf '%s\n' '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1}}'
IFS= read -r _
printf '%s\n' '{"jsonrpc":"2.0","id":2,"result":{"sessionId":"acp_stall_1"}}'
sleep 30
""",
          )
        val hugePrompt = "x".repeat(512_000)
        withTimeout(5_000) {
          assertFailsWith<TimeoutCancellationException> {
            AcpLocalAgentRunner(timeoutMillis = 400)
              .run(AcpHarness.CodexAcp, executable, directory, hugePrompt, null)
          }
        }
      } finally {
        directory.toFile().deleteRecursively()
      }
    }
  }

private fun fixture(directory: Path, body: String): Path {
  val executable = directory.resolve("fake-acp-agent")
  Files.writeString(executable, "#!/bin/sh\n$body\n")
  assertTrue(executable.toFile().setExecutable(true))
  return executable
}
