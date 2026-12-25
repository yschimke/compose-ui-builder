package ee.schimke.composeai.uibuilder.guidelines

import de.infix.testBalloon.framework.core.TestConfig
import de.infix.testBalloon.framework.core.testScope
import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

val DesignGuidelinesTest by
  testSuite(testConfig = TestConfig.testScope(isEnabled = false)) {
    test("the embedded rules are the docs file, and every rule is complete and uniquely named") {
      val file = File("../docs/guidelines/android-design-guidelines.json").readText()
      // Embedded at build time by :ui-builder-export:embedDesignGuidelines, so they cannot drift.
      assertEquals(
        Json { ignoreUnknownKeys = true }
          .decodeFromString(DesignGuidelineRuleSet.serializer(), file),
        DesignGuidelineRuleSet.Bundled,
      )
      val rules = DesignGuidelineRuleSet.Bundled.rules
      assertEquals(rules.size, rules.map { it.id }.toSet().size)
      rules.forEach { rule ->
        assertTrue(rule.kind == "structure" || rule.kind == "visual", rule.id)
        assertTrue(rule.severity == "warning" || rule.severity == "info", rule.id)
        assertTrue('?' in rule.check, rule.id)
        assertTrue(RULE_SOURCES.any { rule.source.startsWith(it) }, rule.id)
      }
      assertTrue(DesignGuidelineRuleSet.Bundled.forPlatform("wear").isNotEmpty())
      assertTrue(DesignGuidelineRuleSet.Bundled.forPlatform("glasses").isNotEmpty())
    }

    test("the platform comes from the catalog") {
      assertEquals("wear", DesignGuidelinePrompt.platformOf("wear-m3"))
      assertEquals("wear", DesignGuidelinePrompt.platformOf("remote-m3"))
      assertEquals("glasses", DesignGuidelinePrompt.platformOf("glimmer"))
      assertEquals("mobile", DesignGuidelinePrompt.platformOf("m3"))
      assertNull(DesignGuidelinePrompt.platformOf("compose-foundation"))
    }

    test("the outline is the tree a model reads, and the request carries the rules") {
      val encoded = DesignGuidelineController.encode(wearDocument())
      val outline = DesignGuidelinePrompt.outline(encoded)
      assertTrue("- screen: wear-m3/screen-scaffold {timeText=\"10:10\"}" in outline, outline)
      assertTrue("- stop: wear-m3/button {label=\"Stop\"} modifiers[width(value=80)]" in outline)

      val rules =
        DesignGuidelineRuleSet.Bundled.forPlatform("wear", "screen").filterNot { it.visual }
      val request =
        DesignGuidelinePrompt.prepare(
          DesignGuidelineRuleSet.Bundled,
          "workout",
          3,
          encoded,
          null,
          null,
        )
      assertEquals(rules.map { it.id }, request.rules.asked.map { it.id })
      val body = DesignGuidelinePrompt.body(request, "m")
      val content = body["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonArray
      assertEquals(1, content.size)
      val text = content.single().jsonObject["text"]!!.jsonPrimitive.content
      rules.forEach { assertTrue("ruleId: ${it.id}" in text, it.id) }
      assertEquals("m", body["model"]!!.jsonPrimitive.content)
    }

    test("confident failures on asked rules become findings on nodes that exist") {
      val asked = DesignGuidelineRuleSet.Bundled.forPlatform("wear")
      val findings =
        DesignGuidelinePrompt.findings(
          DesignGuidelinePrompt.parseVerdicts(
            """
          {"verdicts":[
            {"ruleId":"wear.layout.responsive-width","verdict":"fail","confidence":0.8,
              "nodeIds":["stop","ghost"],"reason":"Fixed width."},
            {"ruleId":"wear.touch-target-48dp","verdict":"fail","confidence":0.2,"nodeIds":[],"reason":"?"},
            {"ruleId":"glasses.lists.one-per-view","verdict":"fail","confidence":0.9,"nodeIds":[],"reason":"!"},
            {"ruleId":"wear.layout.time-text-shown","verdict":"pass","confidence":0.9,"nodeIds":[],"reason":""}
          ]}
          """,
          ),
          asked,
          setOf("screen", "stop"),
        )
      val finding = findings.single()
      assertEquals("wear.layout.responsive-width", finding.rule.id)
      assertEquals(listOf("stop"), finding.nodeIds)
      assertEquals(80, finding.confidencePercent)
    }

    test("a component's body is outlined once, and each placement names it") {
      val document =
        Json.parseToJsonElement(
            """
          {
            "roots": ["screen"],
            "components": {"card": {"name": "Card", "root": "card-root"}},
            "nodes": {
              "screen": {"componentId": "layout/column", "slots": {"children": ["a"]}},
              "a": {"componentId": "design/component-instance",
                "component": {"componentKey": "card",
                  "arguments": {"title": {"type": "string", "value": "Hi"}}}},
              "card-root": {"componentId": "wear-m3/card", "slots": {"content": ["t"]}},
              "t": {"componentId": "wear-m3/text",
                "properties": {"text": {"type": "binding", "value": "title"}}}
            }
          }
          """,
          )
          .jsonObject
      val outline = DesignGuidelinePrompt.outline(document)
      assertTrue(
        "- a: design/component-instance instance of card (title=\"Hi\")" in outline,
        outline,
      )
      assertTrue("component card (Card):\n  - card-root: wear-m3/card" in outline, outline)
      assertFalse("more nodes not shown" in outline, outline)
    }

    test("the prompt preview includes generated source when the host can export it") {
      val host = FakeHost()
      val controller = DesignGuidelineController(host)
      val document = wearDocument()

      controller.preview(document, DesignGuidelineController.encode(document))
      val without =
        assertIs<DesignGuidelineController.PromptView.Shown>(controller.prompt.value).request
      assertFalse(without.sourceAttached)
      assertTrue(without.provenance.any { "No Compose source" in it })

      host.sourceText = "@Composable fun Workout() { Button(Modifier.width(80.dp)) {} }"
      controller.preview(document, DesignGuidelineController.encode(document))
      val with =
        assertIs<DesignGuidelineController.PromptView.Shown>(controller.prompt.value).request
      assertTrue(with.sourceAttached)
      assertTrue("Modifier.width(80.dp)" in with.userText, with.userText)
    }

    test("the prompt is shown without a server key, and prefers the host's request") {
      val host = FakeHost()
      val controller = DesignGuidelineController(host)
      val document = wearDocument()

      controller.preview(document, DesignGuidelineController.encode(document))
      val shown = assertIs<DesignGuidelineController.PromptView.Shown>(controller.prompt.value)
      val request = shown.request
      assertEquals(DesignGuidelineRequest.SCHEMA, request.schema)
      assertEquals("wear", request.platform)
      assertEquals(GUIDELINE_RULES_URL, request.rules.source)
      assertTrue(
        request.provenance.any { "No picture is attached" in it },
        request.provenance.toString(),
      )
      assertTrue("ruleId: wear.layout.responsive-width" in request.userText)

      host.hosted =
        request.copy(
          pictures =
            listOf(
              DesignGuidelinePicture(
                DesignGuidelinePicture.UNROLLED,
                "Picture 2 (unrolled picture)",
                192,
                768,
                "data:image/png;base64,BBBB",
              ),
            ),
        )
      controller.preview(document, DesignGuidelineController.encode(document))
      assertEquals(
        host.hosted,
        assertIs<DesignGuidelineController.PromptView.Shown>(controller.prompt.value).request,
      )

      controller.hidePrompt()
      assertIs<DesignGuidelineController.PromptView.Hidden>(controller.prompt.value)
    }

    test("a recorded result reads back as findings") {
      val host = FakeHost()
      host.recorded =
        DesignGuidelineRecord(
          designId = "workout",
          revision = 2,
          model = "anthropic/claude-haiku-5.5",
          rulesVersion = 3,
          asked = listOf("wear.layout.responsive-width", "wear.from-a-newer-set"),
          verdicts =
            DesignGuidelinePrompt.parseVerdicts(
              """
        {"verdicts":[
          {"ruleId":"wear.layout.responsive-width","verdict":"fail","confidence":0.8,
            "nodeIds":["stop"],"reason":"Fixed width."},
          {"ruleId":"wear.from-a-newer-set","verdict":"fail","confidence":0.9,
            "nodeIds":[],"reason":"Kept."}
        ]}
        """,
            ),
          ranBy = "agent:review-bot",
        )
      val controller = DesignGuidelineController(host)

      controller.loadShared()

      val shared = controller.shared.value!!
      assertEquals("agent:review-bot", shared.ranBy)
      assertEquals(2, shared.revision)
      assertEquals(
        listOf("wear.layout.responsive-width", "wear.from-a-newer-set"),
        shared.findings.map { it.rule.id },
      )
    }

    test("an account the server allows checks on the server's key") {
      val host = FakeHost()
      host.access =
        DesignGuidelineHost.ServerCheckAccess(true, "deepseek/deepseek-v4.1-flash", null)
      host.serverOutcome =
        DesignGuidelineHost.ServerCheckOutcome.Recorded(
          DesignGuidelineRecord(
            revision = 3,
            model = "deepseek/deepseek-v4.1-flash",
            rulesVersion = 6,
            asked = listOf("wear.layout.responsive-width"),
            verdicts =
              DesignGuidelinePrompt.parseVerdicts(
                """{"verdicts":[{"ruleId":"wear.layout.responsive-width","verdict":"fail",""" +
                  """"confidence":0.9,"nodeIds":["stop"],"reason":"Fixed width."}]}""",
              ),
            ranBy = "github:yschimke",
            servedModel = "deepseek/deepseek-v4.1-flash",
          ),
        )
      val controller = DesignGuidelineController(host)
      assertIs<DesignGuidelineState.AgentOnly>(controller.state.value)

      controller.loadAccess()
      assertIs<DesignGuidelineState.ServerReady>(controller.state.value)
      assertTrue(controller.canUseServer)
      controller.check(wearDocument())

      val result = assertIs<DesignGuidelineState.ServerReady>(controller.state.value).result!!
      assertEquals(listOf("wear.layout.responsive-width"), result.findings.map { it.rule.id })
      assertEquals("github:yschimke", result.ranBy)
      assertEquals("github:yschimke", controller.shared.value!!.ranBy)
    }

    test("an account the server does not allow stays in agent-only handoff state") {
      val host = FakeHost()
      host.access =
        DesignGuidelineHost.ServerCheckAccess(false, null, "not enabled for this account")
      val controller = DesignGuidelineController(host)
      controller.loadAccess()
      assertIs<DesignGuidelineState.AgentOnly>(controller.state.value)
      assertFalse(controller.canUseServer)
    }

    test("agent guidelines prompt names the design and both MCP tools") {
      val prompt = agentGuidelinesPrompt("workout-screen")
      assertTrue("workout-screen" in prompt)
      assertTrue("ui_builder_guidelines_prompt" in prompt)
      assertTrue("ui_builder_record_guidelines" in prompt)
    }

    test("a record from before a rule was renamed still reads as that rule") {
      val record =
        DesignGuidelineRecord(
          revision = 1,
          model = "m",
          rulesVersion = 5,
          asked = listOf("wear.containers-have-actions"),
          verdicts =
            DesignGuidelinePrompt.parseVerdicts(
              """{"verdicts":[{"ruleId":"wear.containers-have-actions","verdict":"fail",""" +
                """"confidence":0.9,"nodeIds":["stop"],"reason":"No action."}]}""",
            ),
        )
      val finding = record.toResult(DesignGuidelineRuleSet.Bundled).findings.single()
      assertEquals("wear.containers-have-actions", finding.rule.id)
      assertTrue(finding.rule.guidance.isNotBlank(), "the renamed rule's guidance is found")
    }
  }

private class FakeHost : DesignGuidelineHost {
  var sourceText: String? = null
  var hosted: DesignGuidelineRequest? = null
  var recorded: DesignGuidelineRecord? = null
  var access: DesignGuidelineHost.ServerCheckAccess? = null
  var serverOutcome: DesignGuidelineHost.ServerCheckOutcome =
    DesignGuidelineHost.ServerCheckOutcome.Refused("none")

  override suspend fun source(document: UiBuilderDocument) = sourceText

  override suspend fun hostedRequest(document: UiBuilderDocument) = hosted

  override suspend fun sharedResult() = recorded

  override suspend fun serverAccess() = access

  override suspend fun runServerCheck(document: UiBuilderDocument) = serverOutcome
}

private fun wearDocument(): UiBuilderDocument =
  Json.decodeFromString(
    UiBuilderDocument.serializer(),
    """
      {
        "schema": "compose-ui-builder-document/v1-candidate",
        "id": "workout",
        "title": "Workout",
        "revision": 3,
        "catalogPin": {"systemId": "wear-m3"},
        "environment": {"widthDp": 192, "heightDp": 192, "theme": "dark"},
        "stateVariables": {},
        "roots": ["screen"],
        "nodes": {
          "screen": {"id": "screen", "componentId": "wear-m3/screen-scaffold",
            "properties": {"timeText": {"type": "string", "value": "10:10"}},
            "slots": {"content": ["stop"]}},
          "stop": {"id": "stop", "componentId": "wear-m3/button",
            "properties": {"label": {"type": "string", "value": "Stop"}},
            "modifiers": [{"type": "width", "value": 80}]}
        }
      }
      """,
  )

@Suppress("unused")
private fun JsonObject.text(name: String) = (this[name] as JsonPrimitive).content

/**
 * Where a rule's guidance may be quoted from: developer.android.com design guides and agent skills,
 * the Material 3 site, the Wear OS Material 3 Figma kit, and androidx sources. All https, as
 * compose-ai-tools' validator requires of a catalog's published guidelines.
 */
private val RULE_SOURCES =
  listOf(
    "https://developer.android.com/",
    "https://m3.material.io/",
    "https://www.figma.com/design/",
    "https://github.com/androidx/androidx/blob/androidx-main/",
  )
