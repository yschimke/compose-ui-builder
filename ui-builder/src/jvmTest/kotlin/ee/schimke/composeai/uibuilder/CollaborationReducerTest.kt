package ee.schimke.composeai.uibuilder

import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.capability.CapabilityBenchmark
import ee.schimke.composeai.uibuilder.capability.CapabilityCatalog
import ee.schimke.composeai.uibuilder.capability.CapabilityValidator
import ee.schimke.composeai.uibuilder.capability.ComponentCapability
import ee.schimke.composeai.uibuilder.capability.PropertyCapability
import ee.schimke.composeai.uibuilder.capability.WasmAdapterStatus
import ee.schimke.composeai.uibuilder.capability.WasmCapability
import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import ee.schimke.composeai.uibuilder.export.UiBuilderDocumentHome
import ee.schimke.composeai.uibuilder.export.UiBuilderNode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

val CollaborationReducerTest by testSuite {
  test("canonical content excludes home identity metadata") {
    val document = document()

    assertEquals(
      canonicalDocument(document),
      canonicalDocument(
        document.copy(home = UiBuilderDocumentHome.Server("https://preview.coo.ee", document.id)),
      ),
    )
  }

  test("a command can edit a document with a detached component body") {
    val base = document()
    val placed =
      base.copy(
        nodes =
          base.nodes +
            mapOf(
              "container" to
                base.nodes
                  .getValue("container")
                  .copy(slots = mapOf("items" to listOf("a", "b", "place"))),
              "place" to
                UiBuilderNode(
                  "place",
                  "design/component-instance",
                  component = Json.parseToJsonElement("""{"componentKey":"cell"}""") as JsonObject,
                ),
              "body" to base.nodes.getValue("child").copy(id = "body"),
            ),
        components =
          Json.parseToJsonElement("""{"cell":{"name":"Cell","root":"body"}}""") as JsonObject,
      )
    val command =
      command(
        "edit-with-component",
        4,
        DesignOperation.SetProperty("a", "text", typed("string", JsonPrimitive("updated"))),
      )
    val application =
      CollaborationReducer.apply(CollaborationState(placed), command, catalogPropertyValidator())
    assertIs<CommandOutcome.Accepted>(application.outcome)
    assertEquals(5, application.state.document.revision)
    assertEquals(placed.components, application.state.document.components)
    assertEquals(placed.nodes.getValue("body"), application.state.document.nodes.getValue("body"))
    val cyclic =
      placed.copy(
        nodes = placed.nodes + ("body" to placed.nodes.getValue("place").copy(id = "body")),
      )
    val refused =
      CollaborationReducer.apply(CollaborationState(cyclic), command, catalogPropertyValidator())
    assertEquals(RejectionCode.CYCLE, assertIs<CommandOutcome.Rejected>(refused.outcome).code)
  }

  test("typed command schema round trips with stable operation discriminators") {
    val command =
      command(
        "wire",
        4,
        DesignOperation.InsertNode(UiBuilderNode("inserted", "button")),
        DesignOperation.MoveNode("b", ParentSlot("container", "items"), "a"),
        DesignOperation.DeleteNode("a"),
        DesignOperation.RestoreNode("a"),
        DesignOperation.SetProperty("b", "enabled", typed("bool", JsonPrimitive(true))),
      )
    val encoded = Json.encodeToString(command)

    assertTrue(encoded.contains("\"type\":\"insertNode\""))
    assertTrue(encoded.contains("\"type\":\"moveNode\""))
    assertTrue(encoded.contains("\"type\":\"deleteNode\""))
    assertTrue(encoded.contains("\"type\":\"restoreNode\""))
    assertTrue(encoded.contains("\"type\":\"setProperty\""))
    assertEquals(command, Json.decodeFromString<DesignCommand>(encoded))

    val undo = UndoCommand("design", "undo", "actor-a", "browser-a", 5, "wire")
    val redo = RedoCommand("design", "redo", "actor-a", "browser-a", 6, "undo")
    assertEquals(undo, Json.decodeFromString<UndoCommand>(Json.encodeToString(undo)))
    assertEquals(redo, Json.decodeFromString<RedoCommand>(Json.encodeToString(redo)))
  }

  test("an atomic batch commits one revision") {
    val application =
      CollaborationReducer.apply(
        CollaborationState(document()),
        command(
          "batch-1",
          4,
          DesignOperation.SetProperty("a", "text", typed("string", JsonPrimitive("updated"))),
          DesignOperation.SetProperty("b", "enabled", typed("bool", JsonPrimitive(false))),
        ),
        catalogPropertyValidator(),
      )

    val accepted = assertIs<CommandOutcome.Accepted>(application.outcome)
    assertEquals(5, accepted.committedRevision)
    assertFalse(accepted.idempotentReplay)
    assertEquals(
      typed("string", JsonPrimitive("updated")),
      application.state.document.nodes.getValue("a").properties["text"],
    )
    assertEquals(
      typed("bool", JsonPrimitive(false)),
      application.state.document.nodes.getValue("b").properties["enabled"],
    )
  }

  test("insert can add the first child without an anchor") {
    val base = document()
    val emptyContainer =
      base.nodes
        .getValue("container")
        .copy(slots = mapOf("items" to emptyList(), "extras" to listOf("b")))
    val initial =
      CollaborationState(
        base.copy(
          roots = listOf("container"),
          nodes = mapOf("container" to emptyContainer, "b" to base.nodes.getValue("b")),
        ),
      )
    val application =
      CollaborationReducer.apply(
        initial,
        command(
          "first-child",
          4,
          DesignOperation.InsertNode(
            UiBuilderNode("inserted", "text"),
            ParentSlot("container", "items"),
            afterNodeId = null,
          ),
        ),
      )

    assertIs<CommandOutcome.Accepted>(application.outcome)
    assertEquals(
      listOf("inserted"),
      application.state.document.nodes.getValue("container").slots.getValue("items"),
    )
  }

  test("property mutation without capability validator is rejected before the batch runs") {
    val initial = CollaborationState(document())
    val application =
      CollaborationReducer.apply(
        initial,
        command(
          "missing-validator",
          4,
          DesignOperation.MoveNode("b", ParentSlot("container", "items"), afterNodeId = "a"),
          DesignOperation.SetProperty("a", "text", typed("string", JsonPrimitive("unsafe"))),
        ),
      )

    val rejected = assertIs<CommandOutcome.Rejected>(application.outcome)
    assertEquals(RejectionCode.MISSING_PROPERTY_VALIDATOR, rejected.code)
    assertEquals(1, rejected.operationIndex)
    assertEquals("a", rejected.nodeId)
    assertEquals("text", rejected.field)
    assertNoDesignMutation(initial, application.state)
  }

  test("an untyped property object rejects its whole batch with a located diagnostic") {
    val initial = CollaborationState(document())
    val malformed = buildJsonObject { put("value", false) }
    val application =
      CollaborationReducer.apply(
        initial,
        command(
          "malformed-property",
          4,
          DesignOperation.SetProperty("a", "text", typed("string", JsonPrimitive("rolled-back"))),
          DesignOperation.SetProperty("b", "enabled", malformed),
        ),
        catalogPropertyValidator(),
      )

    val rejected = assertIs<CommandOutcome.Rejected>(application.outcome)
    assertEquals(RejectionCode.MALFORMED_PROPERTY, rejected.code)
    assertEquals(1, rejected.operationIndex)
    assertEquals("b", rejected.nodeId)
    assertEquals("enabled", rejected.field)
    assertNoDesignMutation(initial, application.state)
  }

  test("nonsense property wrapper tag is rejected before catalog validation") {
    val initial = CollaborationState(document())
    val nonsense = typed("executeKotlin", JsonPrimitive("println(1)"))
    val application =
      CollaborationReducer.apply(
        initial,
        command(
          "nonsense-wrapper",
          4,
          DesignOperation.SetProperty("a", "text", nonsense),
        ),
        catalogPropertyValidator(),
      )

    val rejected = assertIs<CommandOutcome.Rejected>(application.outcome)
    assertEquals(RejectionCode.MALFORMED_PROPERTY, rejected.code)
    assertEquals(0, rejected.operationIndex)
    assertEquals("a", rejected.nodeId)
    assertEquals("text", rejected.field)
    assertNoDesignMutation(initial, application.state)
  }

  test("state wrapper with literal shape is rejected before catalog validation") {
    val initial = CollaborationState(document())
    val mismatched = typed("state", JsonPrimitive("selectedTrack"))
    val application =
      CollaborationReducer.apply(
        initial,
        command(
          "mismatched-wrapper",
          4,
          DesignOperation.SetProperty("a", "text", mismatched),
        ),
        catalogPropertyValidator(),
      )

    val rejected = assertIs<CommandOutcome.Rejected>(application.outcome)
    assertEquals(RejectionCode.MALFORMED_PROPERTY, rejected.code)
    assertEquals("a", rejected.nodeId)
    assertEquals("text", rejected.field)
    assertNoDesignMutation(initial, application.state)
  }

  test("catalog hook rejects unknown property atomically") {
    val initial = CollaborationState(document())
    val application =
      CollaborationReducer.apply(
        initial,
        command(
          "unknown-property",
          4,
          DesignOperation.SetProperty("a", "madeUp", typed("string", JsonPrimitive("x"))),
        ),
        catalogPropertyValidator(),
      )

    val rejected = assertIs<CommandOutcome.Rejected>(application.outcome)
    assertEquals(RejectionCode.INVALID_PROPERTY, rejected.code)
    assertEquals(0, rejected.operationIndex)
    assertEquals("a", rejected.nodeId)
    assertEquals("madeUp", rejected.field)
    assertNoDesignMutation(initial, application.state)
  }

  test("catalog hook rejects property value with wrong JSON type atomically") {
    val initial = CollaborationState(document())
    val application =
      CollaborationReducer.apply(
        initial,
        command(
          "wrong-property-type",
          4,
          DesignOperation.SetProperty("b", "enabled", typed("bool", JsonPrimitive("yes"))),
        ),
        catalogPropertyValidator(),
      )

    val rejected = assertIs<CommandOutcome.Rejected>(application.outcome)
    assertEquals(RejectionCode.INVALID_PROPERTY, rejected.code)
    assertEquals("b", rejected.nodeId)
    assertEquals("enabled", rejected.field)
    assertNoDesignMutation(initial, application.state)
  }

  test("a failed later operation rolls back the whole batch") {
    val initial = CollaborationState(document())
    val application =
      CollaborationReducer.apply(
        initial,
        command(
          "batch-invalid",
          4,
          DesignOperation.SetProperty(
            "a",
            "text",
            typed("string", JsonPrimitive("must-not-commit")),
          ),
          DesignOperation.MoveNode("missing"),
        ),
        catalogPropertyValidator(),
      )

    val rejected = assertIs<CommandOutcome.Rejected>(application.outcome)
    assertEquals(RejectionCode.UNKNOWN_NODE, rejected.code)
    assertEquals(1, rejected.operationIndex)
    assertNoDesignMutation(initial, application.state)
    assertEquals(
      typed("string", JsonPrimitive("original")),
      application.state.document.nodes.getValue("a").properties["text"],
    )
  }

  test("stale scalar writes commit in server order and accepted retries remain idempotent") {
    val initial = CollaborationState(document())
    val firstCommand =
      command(
        "first",
        4,
        DesignOperation.SetProperty("a", "text", typed("string", JsonPrimitive("one"))),
      )
    val propertyValidator = catalogPropertyValidator()
    val first = CollaborationReducer.apply(initial, firstCommand, propertyValidator)
    val second =
      CollaborationReducer.apply(
        first.state,
        command(
          "second",
          5,
          DesignOperation.SetProperty("a", "text", typed("string", JsonPrimitive("two"))),
        ),
        propertyValidator,
      )

    val stale =
      CollaborationReducer.apply(
        second.state,
        command(
          "stale",
          4,
          DesignOperation.SetProperty("a", "text", typed("string", JsonPrimitive("stale"))),
        ),
        propertyValidator,
      )
    val staleOutcome = assertIs<CommandOutcome.Accepted>(stale.outcome)
    assertEquals(7, staleOutcome.committedRevision)
    assertEquals(
      listOf(ConflictNotice(ConflictCode.STALE_PROPERTY_WRITE, "a", "text", 6)),
      staleOutcome.conflicts,
    )
    assertEquals(
      typed("string", JsonPrimitive("stale")),
      stale.state.document.nodes.getValue("a").properties["text"],
    )

    val retry = CollaborationReducer.apply(stale.state, firstCommand, propertyValidator)
    val outcome = assertIs<CommandOutcome.Accepted>(retry.outcome)
    assertTrue(outcome.idempotentReplay)
    assertEquals(5, outcome.committedRevision)
    assertSame(stale.state, retry.state)
    assertEquals(
      typed("string", JsonPrimitive("stale")),
      retry.state.document.nodes.getValue("a").properties["text"],
    )
  }

  test("reusing an operation id for different content is rejected") {
    val first =
      CollaborationReducer.apply(
        CollaborationState(document()),
        command(
          "same-id",
          4,
          DesignOperation.SetProperty("a", "text", typed("string", JsonPrimitive("one"))),
        ),
        catalogPropertyValidator(),
      )
    val collision =
      CollaborationReducer.apply(
        first.state,
        command(
          "same-id",
          4,
          DesignOperation.SetProperty("a", "text", typed("string", JsonPrimitive("other"))),
        ),
        catalogPropertyValidator(),
      )

    assertEquals(
      RejectionCode.OPERATION_ID_REUSED,
      assertIs<CommandOutcome.Rejected>(collision.outcome).code,
    )
    assertSame(first.state, collision.state)
  }

  test("move uses stable neighbours and rejects cycles atomically") {
    val moved =
      CollaborationReducer.apply(
        CollaborationState(document()),
        command(
          "move",
          4,
          DesignOperation.MoveNode("b", ParentSlot("container", "items"), afterNodeId = "a"),
        ),
      )
    assertEquals(
      listOf("a", "b"),
      moved.state.document.nodes.getValue("container").slots.getValue("items"),
    )
    assertEquals(listOf("container"), moved.state.document.roots)

    val cycle =
      CollaborationReducer.apply(
        moved.state,
        command(
          "cycle",
          5,
          DesignOperation.MoveNode("container", ParentSlot("a", "content")),
        ),
      )
    assertEquals(RejectionCode.CYCLE, assertIs<CommandOutcome.Rejected>(cycle.outcome).code)
    assertNoDesignMutation(moved.state, cycle.state)
  }

  test("delete tombstones a subtree and restore uses its stable original location") {
    val initial = CollaborationState(document())
    val deleted =
      CollaborationReducer.apply(
        initial,
        command("delete", 4, DesignOperation.DeleteNode("a")),
      )
    assertNull(deleted.state.document.nodes["a"])
    assertNull(deleted.state.document.nodes["child"])
    assertEquals(listOf("container"), deleted.state.document.roots)
    assertEquals(emptyList(), deleted.state.document.nodes.getValue("container").slots["items"])
    assertEquals(setOf("a", "child"), deleted.state.tombstones.getValue("a").nodes.keys)

    val mutateDeleted =
      CollaborationReducer.apply(
        deleted.state,
        command(
          "mutate-deleted",
          5,
          DesignOperation.SetProperty("child", "text", typed("string", JsonPrimitive("no"))),
        ),
        catalogPropertyValidator(),
      )
    assertEquals(
      RejectionCode.DELETED_NODE,
      assertIs<CommandOutcome.Rejected>(mutateDeleted.outcome).code,
    )

    val restored =
      CollaborationReducer.apply(
        deleted.state,
        command("restore", 5, DesignOperation.RestoreNode("a")),
      )
    assertEquals(
      listOf("a"),
      restored.state.document.nodes.getValue("container").slots.getValue("items"),
    )
    assertEquals(
      typed("string", JsonPrimitive("original")),
      restored.state.document.nodes.getValue("a").properties["text"],
    )
    assertTrue(restored.state.tombstones.isEmpty())
  }

  test("restore falls back to the surviving next neighbour when previous neighbour moved") {
    val initial = CollaborationState(documentWithSiblings())
    val deleted =
      CollaborationReducer.apply(initial, command("delete-a", 4, DesignOperation.DeleteNode("a")))
    val movedAnchor =
      CollaborationReducer.apply(
        deleted.state,
        // Out of `items` and into the container's other slot: the point is that `a`'s previous
        // neighbour has left the slot, and a move to the root list would now make a second root.
        command(
          "move-anchor",
          5,
          DesignOperation.MoveNode("anchor", ParentSlot("container", "extras"), afterNodeId = "b"),
        ),
      )
    val restored =
      CollaborationReducer.apply(
        movedAnchor.state,
        command("restore-a", 6, DesignOperation.RestoreNode("a")),
      )

    assertIs<CommandOutcome.Accepted>(restored.outcome)
    assertEquals(
      listOf("a", "tail"),
      restored.state.document.nodes.getValue("container").slots.getValue("items"),
    )
  }

  test("restore falls back to the surviving next neighbour when previous neighbour was deleted") {
    val initial = CollaborationState(documentWithSiblings())
    val deleted =
      CollaborationReducer.apply(initial, command("delete-a", 4, DesignOperation.DeleteNode("a")))
    val deletedAnchor =
      CollaborationReducer.apply(
        deleted.state,
        command("delete-anchor", 5, DesignOperation.DeleteNode("anchor")),
      )
    val restored =
      CollaborationReducer.apply(
        deletedAnchor.state,
        command("restore-a", 6, DesignOperation.RestoreNode("a")),
      )

    assertIs<CommandOutcome.Accepted>(restored.outcome)
    assertEquals(
      listOf("a", "tail"),
      restored.state.document.nodes.getValue("container").slots.getValue("items"),
    )
  }

  test("the same command log replays to identical canonical state") {
    val commands =
      listOf(
        command(
          "property",
          4,
          DesignOperation.SetProperty("a", "text", typed("string", JsonPrimitive("replayed"))),
        ),
        command(
          "move",
          5,
          DesignOperation.MoveNode("b", ParentSlot("container", "items"), afterNodeId = "a"),
        ),
        command("delete", 6, DesignOperation.DeleteNode("a")),
        command("restore", 7, DesignOperation.RestoreNode("a")),
      )
    val propertyValidator = catalogPropertyValidator()
    val one = CollaborationReducer.replay(document(), commands, propertyValidator)
    val two = CollaborationReducer.replay(document(), commands, propertyValidator)

    assertIs<CommandOutcome.Accepted>(one.outcome)
    assertEquals(one.state.document, two.state.document)
    assertEquals(one.state.tombstones, two.state.tombstones)
    assertEquals(one.state.acceptedCommands, two.state.acceptedCommands)
    assertEquals(canonicalDocument(one.state.document), canonicalDocument(two.state.document))
  }

  test("undo of an unset on a node since deleted is refused") {
    val unset = accept(command("unset", 4, DesignOperation.RemoveNodeProperty("a", "text")))
    val deleted = accept(command("delete", 5, DesignOperation.DeleteNode("a")), unset)

    assertUnsafe(CollaborationReducer.undo(deleted, undo("undo", 6, "unset")))
  }

  test("redo of an unset on a node since deleted is refused") {
    val unset = accept(command("set", 4, DesignOperation.RemoveNodeProperty("a", "text")))
    val undone = CollaborationReducer.undo(unset, undo("undo", 5, "set")).state
    val deleted = accept(command("delete", 6, DesignOperation.DeleteNode("a")), undone)

    assertUnsafe(
      CollaborationReducer.redo(
        deleted,
        RedoCommand("design", "redo", "actor-a", "browser-a", 7, "undo"),
      ),
    )
  }

  for ((what, write) in
    listOf(
      "property" to DesignOperation.SetProperty("a", "text", typed("string", JsonPrimitive("new"))),
      "modifier" to DesignOperation.SetModifiers("a", SPACED),
    )) {
    test("a $what write that overwrites an unseen undo says so") {
      val written = accept(command("write", 4, write))
      val undone = CollaborationReducer.undo(written, undo("undo", 5, "write")).state

      // Written from revision 5, which still showed what the undo took back in revision 6.
      val stale = CollaborationReducer.apply(undone, command("stale", 5, write), ANY_PROPERTY_VALUE)

      val conflict = assertIs<CommandOutcome.Accepted>(stale.outcome).conflicts.single()
      assertEquals(ConflictCode.STALE_PROPERTY_WRITE, conflict.code)
      assertEquals(6, conflict.overwrittenRevision)
    }
  }

  for ((what, later) in
    listOf(
      "modifiers" to DesignOperation.SetModifiers("new", SPACED),
      "a child" to
        DesignOperation.InsertNode(UiBuilderNode("inner", "text"), ParentSlot("new", "content")),
      "a moved node" to DesignOperation.MoveNode("b", ParentSlot("new", "content")),
    )) {
    test("undo of an insert since given $what is refused, and replays if once accepted") {
      val inserted =
        accept(
          command(
            "insert",
            4,
            DesignOperation.InsertNode(UiBuilderNode("new", "column"), ParentSlot("a", "content")),
          ),
        )
      val edited = accept(command("later", 5, later), inserted)

      assertUnsafe(CollaborationReducer.undo(edited, undo("undo", 6, "insert")))

      val stored =
        CollaborationReducer.undo(edited, undo("undo", 6, "insert"), acceptedBefore = true)
      assertIs<CommandOutcome.Accepted>(stored.outcome)
      assertFalse("new" in stored.state.document.nodes)
    }
  }

  test("an insert after a node someone else has since deleted lands where it was") {
    val deleted =
      accept(
        command("delete", 4, DesignOperation.DeleteNode("a")),
        CollaborationState(documentWithSiblings()),
      )
    val inserted =
      accept(
        command(
          "insert",
          4,
          DesignOperation.InsertNode(
            UiBuilderNode("new", "text"),
            ParentSlot("container", "items"),
            afterNodeId = "a",
          ),
        ),
        deleted,
      )

    assertEquals(
      listOf("anchor", "new", "tail"),
      inserted.document.nodes.getValue("container").slots["items"],
    )
  }

  test("places at the front of a slot name its first child, as the batch will have left it") {
    val items = ParentSlot("container", "items")
    val document = documentWithSiblings()

    assertEquals(
      listOf(
        DesignOperation.MoveNode("a", items, beforeNodeId = "anchor"),
        DesignOperation.InsertNode(UiBuilderNode("new", "text"), items, beforeNodeId = "a"),
        DesignOperation.MoveNode("anchor", items, afterNodeId = "tail"),
        DesignOperation.MoveNode("b", ParentSlot("tail", "content")),
      ),
      listOf(
          DesignOperation.MoveNode("a", items),
          DesignOperation.InsertNode(UiBuilderNode("new", "text"), items),
          DesignOperation.MoveNode("anchor", items, afterNodeId = "tail"),
          DesignOperation.MoveNode("b", ParentSlot("tail", "content")),
        )
        .withLeadingAnchors(document),
    )
  }
}

private val ANY_PROPERTY_VALUE = CollaborationPropertyValidator { _, _, _, _ -> null }

private val SPACED =
  Json.parseToJsonElement(
    """[{"type":"padding","startDp":4,"topDp":4,"endDp":4,"bottomDp":4}]""",
  ) as JsonArray

private fun accept(
  command: DesignCommand,
  state: CollaborationState = CollaborationState(document()),
): CollaborationState {
  val application = CollaborationReducer.apply(state, command, ANY_PROPERTY_VALUE)
  assertIs<CommandOutcome.Accepted>(application.outcome)
  return application.state
}

private fun undo(operationId: String, baseRevision: Int, target: String) =
  UndoCommand("design", operationId, "actor-a", "browser-a", baseRevision, target)

private fun assertUnsafe(application: CommandApplication) =
  assertEquals(
    RejectionCode.UNSAFE_COMPENSATION,
    assertIs<CommandOutcome.Rejected>(application.outcome).code,
  )

private fun command(
  operationId: String,
  baseRevision: Int,
  vararg operations: DesignOperation,
): DesignCommand =
  DesignCommand(
    designId = "design",
    operationId = operationId,
    actorId = "actor-a",
    clientId = "browser-a",
    baseRevision = baseRevision,
    operations = operations.toList(),
  )

private fun assertNoDesignMutation(before: CollaborationState, after: CollaborationState) {
  assertEquals(before, after.copy(rejectedOperations = before.rejectedOperations))
}

private fun document(): UiBuilderDocument {
  val child = UiBuilderNode(id = "child", componentId = "text")
  val a =
    UiBuilderNode(
      id = "a",
      componentId = "column",
      properties = JsonObject(mapOf("text" to typed("string", JsonPrimitive("original")))),
      slots = mapOf("content" to listOf("child")),
    )
  val b = UiBuilderNode(id = "b", componentId = "button")
  // One root (a second is refused, see yschimke/compose-preview-server#429), so `b` is a second
  // slot of the container, giving the moves below somewhere to move from.
  val container =
    UiBuilderNode(
      id = "container",
      componentId = "column",
      slots = mapOf("items" to listOf("a"), "extras" to listOf("b")),
    )
  return UiBuilderDocument(
    schema = "compose-ui-builder-document/v1",
    id = "design",
    title = "Collaboration",
    revision = 4,
    catalogPin = JsonObject(emptyMap()),
    environment = JsonObject(emptyMap()),
    stateVariables = JsonObject(emptyMap()),
    roots = listOf("container"),
    nodes = mapOf("container" to container, "a" to a, "child" to child, "b" to b),
  )
}

private fun documentWithSiblings(): UiBuilderDocument {
  val base = document()
  val container = base.nodes.getValue("container")
  return base.copy(
    nodes =
      base.nodes +
        mapOf(
          "anchor" to UiBuilderNode(id = "anchor", componentId = "button"),
          "tail" to UiBuilderNode(id = "tail", componentId = "button"),
          "container" to
            container.copy(slots = container.slots + ("items" to listOf("anchor", "a", "tail"))),
        ),
  )
}

private fun typed(type: String, value: JsonPrimitive): JsonObject = buildJsonObject {
  put("type", type)
  put("value", value)
}

private fun catalogPropertyValidator(): CapabilityPropertyWriteValidator {
  fun component(id: String, vararg properties: Pair<String, String>) =
    ComponentCapability(
      componentId = id,
      displayName = id,
      role = "Container",
      properties =
        properties.map { (name, type) ->
          PropertyCapability(name = name, jsonType = JsonPrimitive(type))
        },
      wasm =
        WasmCapability(
          platformSupported = JsonPrimitive(true),
          adapterStatus = WasmAdapterStatus.SUPPORTED,
        ),
    )
  val catalog =
    CapabilityCatalog(
      schema = "compose-ui-builder-capabilities/v1",
      benchmark =
        CapabilityBenchmark(
          id = "collaboration-test",
          sourceRevision = "test",
          catalogSystemId = "test-catalog",
          catalogRevision = "1",
          nativeRuntimeId = "test-runtime",
        ),
      components =
        listOf(
          component("column", "text" to "string"),
          component("button", "enabled" to "boolean"),
          component("text"),
        ),
    )
  return CapabilityPropertyWriteValidator(CapabilityValidator(catalog))
}
