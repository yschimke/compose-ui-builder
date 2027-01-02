package ee.schimke.composeai.uibuilder.client

import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.DesignCommand
import ee.schimke.composeai.uibuilder.DesignOperation
import ee.schimke.composeai.uibuilder.ParentSlot
import ee.schimke.composeai.uibuilder.editor.EditorSubmission
import ee.schimke.composeai.uibuilder.protocol.AcceptedOutcomeV1
import ee.schimke.composeai.uibuilder.protocol.AnimationStateV1
import ee.schimke.composeai.uibuilder.protocol.CatalogReferenceV1
import ee.schimke.composeai.uibuilder.protocol.CommittedOperationV1
import ee.schimke.composeai.uibuilder.protocol.DesignCommandV1
import ee.schimke.composeai.uibuilder.protocol.DesignDocumentV1
import ee.schimke.composeai.uibuilder.protocol.DesignEnvironmentV1
import ee.schimke.composeai.uibuilder.protocol.DesignHomeV1
import ee.schimke.composeai.uibuilder.protocol.DesignNodeV1
import ee.schimke.composeai.uibuilder.protocol.LayoutDirectionV1
import ee.schimke.composeai.uibuilder.protocol.MoveNodeMutationV1
import ee.schimke.composeai.uibuilder.protocol.NodeLocationV1
import ee.schimke.composeai.uibuilder.protocol.NullValueV1
import ee.schimke.composeai.uibuilder.protocol.ParentSlotV1
import ee.schimke.composeai.uibuilder.protocol.RemoveNodePropertyMutationV1
import ee.schimke.composeai.uibuilder.protocol.ServiceDeltaV1
import ee.schimke.composeai.uibuilder.protocol.SetFontScaleEnvironmentChangeV1
import ee.schimke.composeai.uibuilder.protocol.SetLayoutDirectionEnvironmentChangeV1
import ee.schimke.composeai.uibuilder.protocol.SetPropertyMutationV1
import ee.schimke.composeai.uibuilder.protocol.SetThemeEnvironmentChangeV1
import ee.schimke.composeai.uibuilder.protocol.StringValueV1
import ee.schimke.composeai.uibuilder.protocol.ThemeV1
import ee.schimke.composeai.uibuilder.protocol.UpdateEnvironmentMutationV1
import ee.schimke.composeai.uibuilder.protocol.WindowPostureV1
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

val UiBuilderProtocolBridgeTest by testSuite {
  test("canonical protocol hash excludes home identity metadata") {
    val document = protocolDocument(revision = 7, text = "Same content")

    assertEquals(
      document.canonicalDocumentHash(),
      document
        .copy(home = DesignHomeV1.Server("https://preview.coo.ee", "shared-design"))
        .canonicalDocumentHash(),
    )
  }

  test("snapshot document becomes the renderer document without losing ordered content") {
    val protocol =
      DesignDocumentV1(
        schema = "compose-ui-builder/v1",
        id = "shared-design",
        title = "Shared design",
        revision = 7,
        catalogPin = CatalogReferenceV1("m3", "2026.08", "sha256:test", "m3-runtime"),
        environment =
          DesignEnvironmentV1(
            widthDp = 1280,
            heightDp = 800,
            density = 1.0,
            theme = ThemeV1.LIGHT,
            dynamicColor = null,
            locale = "en-US",
            fontScale = 1.0,
            layoutDirection = LayoutDirectionV1.LTR,
            windowPosture = WindowPostureV1.FLAT,
            browserZoomPercent = null,
            fixedTime = null,
            animations = AnimationStateV1.SETTLED,
            networkAccess = null,
            background = null,
          ),
        stateVariables = emptyMap(),
        roots = listOf("first", "second"),
        nodes =
          linkedMapOf(
            "first" to DesignNodeV1("first", "layout/box"),
            "second" to DesignNodeV1("second", "m3/text"),
          ),
      )

    val renderer = protocol.toRendererDocument()

    assertEquals(7, renderer.revision)
    assertEquals(listOf("first", "second"), renderer.roots)
    assertEquals("m3-runtime", renderer.catalogPin["nativeRuntimeId"]?.jsonPrimitive?.content)
    assertEquals(1280, renderer.environment["widthDp"]?.jsonPrimitive?.content?.toInt())
    val createDocument = renderer.copy(revision = 0).toProtocolDocument()
    assertEquals(0, createDocument.revision)
    assertEquals(listOf("first", "second"), createDocument.roots)
  }

  test("editor batch uses the authoritative revision and configured actor envelope") {
    val local =
      DesignCommand(
        designId = "shared-design",
        operationId = "browser-a-editor-operation-0001",
        actorId = "local-placeholder",
        clientId = "browser-a",
        baseRevision = 3,
        operations =
          listOf(
            DesignOperation.SetProperty(
              "title",
              "text",
              buildJsonObject {
                put("type", JsonPrimitive("string"))
                put("value", JsonPrimitive("Observed by B"))
              },
            ),
          ),
      )

    val protocol =
      EditorSubmission.Batch(local)
        .toProtocolSubmission(
          actorId = "actor-a",
          clientId = "browser-a",
          authoritativeRevision = 41,
        )

    val command = assertIs<DesignCommandV1>(protocol)
    assertEquals("actor-a", command.actorId)
    assertEquals("browser-a", command.clientId)
    assertEquals(41, command.baseRevision)
    assertIs<SetPropertyMutationV1>(command.operations.single())
  }

  test(
    "a removal is sent as its own mutation, and either spelling in a delta removes the property",
  ) {
    // `setProperty` with `{"type":"null"}` is an unset (see #480); the client must read it back as
    // one rather than storing a null the canvas treats as a value.
    val local =
      DesignCommand(
        designId = "shared-design",
        operationId = "browser-a-editor-operation-0002",
        actorId = "local-placeholder",
        clientId = "browser-a",
        baseRevision = 7,
        operations = listOf(DesignOperation.RemoveNodeProperty("title", "text")),
      )
    val sent =
      assertIs<DesignCommandV1>(
        EditorSubmission.Batch(local)
          .toProtocolSubmission(
            actorId = "actor-a",
            clientId = "browser-a",
            authoritativeRevision = 7,
          ),
      )
    val mutation = assertIs<RemoveNodePropertyMutationV1>(sent.operations.single())
    assertEquals("title", mutation.nodeId)
    assertEquals("text", mutation.property)

    val before = protocolDocument(revision = 7, text = "Before")
    val committedAt = 1_750_000_010_123
    val title = before.nodes.getValue("title")
    val after =
      before.copy(
        revision = 8,
        updatedAtEpochMillis = committedAt,
        nodes = mapOf("title" to title.copy(properties = title.properties - "text")),
      )
    val command = sent.newBuilder().also { it.operationId = "remote-unset" }.build()
    val accepted =
      AcceptedOutcomeV1(
        operationId = command.operationId,
        committedRevision = 8,
        sequence = 4,
        documentHash = after.canonicalDocumentHash(),
        idempotentReplay = false,
        documentUpdatedAtEpochMillis = committedAt,
      )
    val delta =
      ServiceDeltaV1(
        designId = before.id,
        afterSequence = 3,
        throughSequence = 4,
        currentRevision = 8,
        retainedFromSequence = 0,
        operations = listOf(CommittedOperationV1(command, accepted)),
      )

    val candidate = assertNotNull(before.preparePropertyDelta(before.toRendererDocument(), delta))
    assertTrue(candidate.hasVerifiedHash())
    assertEquals(after, candidate.protocolDocument)
    assertFalse("text" in candidate.rendererDocument.nodes.getValue("title").properties)

    // The null spelling is still what a client written before 2.10.0 sends, and the server echoes
    // it back in the delta as sent; it reads as the same removal.
    val nullWrite =
      delta.copy(
        operations =
          listOf(
            CommittedOperationV1(
              command
                .newBuilder()
                .also {
                  it.operations = listOf(SetPropertyMutationV1("title", "text", NullValueV1))
                }
                .build(),
              accepted,
            ),
          ),
      )
    val fromNull =
      assertNotNull(before.preparePropertyDelta(before.toRendererDocument(), nullWrite))
    assertEquals(after, fromNull.protocolDocument)
    assertFalse("text" in fromNull.rendererDocument.nodes.getValue("title").properties)
  }

  test("a place in front of a sibling reaches the wire") {
    val move = DesignOperation.MoveNode("b", ParentSlot("root", "items"), beforeNodeId = "a")
    val command = DesignCommand("design", "move", "editor", "editor", 1, listOf(move))

    val submission = EditorSubmission.Batch(command).toProtocolSubmission("actor", "client", 1)

    val sent = assertIs<DesignCommandV1>(submission).operations.single()
    assertEquals(
      NodeLocationV1(ParentSlotV1("root", "items"), beforeNodeId = "a"),
      assertIs<MoveNodeMutationV1>(sent).location,
    )
  }

  test("screen environment operations map to typed document mutations") {
    val local =
      DesignCommand(
        designId = "shared-design",
        operationId = "screen-settings",
        actorId = "actor-a",
        clientId = "browser-a",
        baseRevision = 7,
        operations =
          listOf(
            DesignOperation.SetEnvironment("fontScale", JsonPrimitive(1.4)),
            DesignOperation.SetEnvironment("theme", JsonPrimitive("dark")),
            DesignOperation.SetEnvironment("layoutDirection", JsonPrimitive("rtl")),
          ),
      )

    val command =
      assertIs<DesignCommandV1>(
        EditorSubmission.Batch(local)
          .toProtocolSubmission("actor-a", "browser-a", authoritativeRevision = 41),
      )

    assertEquals(41, command.baseRevision)
    assertEquals(
      SetFontScaleEnvironmentChangeV1(1.4),
      assertIs<UpdateEnvironmentMutationV1>(command.operations[0]).changes.single(),
    )
    assertEquals(
      SetThemeEnvironmentChangeV1(ThemeV1.DARK),
      assertIs<UpdateEnvironmentMutationV1>(command.operations[1]).changes.single(),
    )
    assertEquals(
      SetLayoutDirectionEnvironmentChangeV1(LayoutDirectionV1.RTL),
      assertIs<UpdateEnvironmentMutationV1>(command.operations[2]).changes.single(),
    )
  }

  test("authoritative property delta applies only when the server hash verifies") {
    val before = protocolDocument(revision = 7, text = "Before")
    val committedAt = 1_750_000_010_123
    val after =
      protocolDocument(revision = 8, text = "After").copy(updatedAtEpochMillis = committedAt)
    val command =
      DesignCommandV1.Builder(
          designId = before.id,
          operationId = "remote-property",
          actorId = "operator",
          clientId = "browser-a",
          baseRevision = 7,
          operations = listOf(SetPropertyMutationV1("title", "text", StringValueV1("After"))),
        )
        .build()
    val accepted =
      AcceptedOutcomeV1(
        operationId = command.operationId,
        committedRevision = 8,
        sequence = 4,
        documentHash = after.canonicalDocumentHash(),
        idempotentReplay = false,
        documentUpdatedAtEpochMillis = committedAt,
      )
    val delta =
      ServiceDeltaV1(
        designId = before.id,
        afterSequence = 3,
        throughSequence = 4,
        currentRevision = 8,
        retainedFromSequence = 0,
        operations = listOf(CommittedOperationV1(command, accepted)),
      )

    val candidate = assertNotNull(before.preparePropertyDelta(before.toRendererDocument(), delta))
    assertTrue(candidate.hasVerifiedHash())
    val applied = candidate.rendererDocument
    assertEquals(8, applied.revision)
    assertEquals(after, candidate.protocolDocument)
    assertEquals(
      "After",
      applied.nodes
        .getValue("title")
        .properties["text"]
        ?.jsonObject
        ?.get("value")
        ?.jsonPrimitive
        ?.content,
    )
    val wrongHash =
      assertNotNull(
        before.preparePropertyDelta(
          before.toRendererDocument(),
          delta.copy(
            operations =
              listOf(
                CommittedOperationV1(command, accepted.copy(documentHash = "not-the-server-hash")),
              ),
          ),
        ),
      )
    assertFalse(wrongHash.hasVerifiedHash())

    assertEquals(
      null,
      before.preparePropertyDelta(
        before.toRendererDocument(),
        delta.copy(
          operations =
            listOf(
              CommittedOperationV1(
                command,
                accepted.copy(documentUpdatedAtEpochMillis = null),
              ),
            ),
        ),
      ),
      "legacy outcomes without the committed document timestamp require a snapshot",
    )
  }
}

private fun protocolDocument(revision: Long, text: String): DesignDocumentV1 =
  DesignDocumentV1(
    schema = "compose-ui-builder/v1",
    id = "shared-design",
    title = "Shared design",
    revision = revision,
    catalogPin = CatalogReferenceV1("m3", "2026.08", "sha256:test", "m3-runtime"),
    environment =
      DesignEnvironmentV1(
        widthDp = 1280,
        heightDp = 800,
        density = 1.0,
        theme = ThemeV1.LIGHT,
        locale = "en-US",
        fontScale = 1.0,
        layoutDirection = LayoutDirectionV1.LTR,
        windowPosture = WindowPostureV1.FLAT,
        animations = AnimationStateV1.SETTLED,
      ),
    stateVariables = emptyMap(),
    roots = listOf("title"),
    nodes =
      mapOf(
        "title" to
          DesignNodeV1(
            id = "title",
            componentId = "m3/text",
            properties = mapOf("text" to StringValueV1(text)),
          ),
      ),
  )
