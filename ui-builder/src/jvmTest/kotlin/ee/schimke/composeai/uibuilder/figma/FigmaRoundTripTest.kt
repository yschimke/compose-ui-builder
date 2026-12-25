package ee.schimke.composeai.uibuilder.figma

import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.CapabilityDocumentWriteValidator
import ee.schimke.composeai.uibuilder.CapabilityPropertyWriteValidator
import ee.schimke.composeai.uibuilder.CollaborationReducer
import ee.schimke.composeai.uibuilder.CollaborationState
import ee.schimke.composeai.uibuilder.CommandOutcome
import ee.schimke.composeai.uibuilder.DesignCommand
import ee.schimke.composeai.uibuilder.DesignOperation
import ee.schimke.composeai.uibuilder.capability.CapabilityCatalogParser
import ee.schimke.composeai.uibuilder.capability.CapabilityValidator
import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import ee.schimke.composeai.uibuilder.export.UiBuilderReducer
import ee.schimke.composeai.uibuilder.export.optionalString
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * A designer's edits to an exported frame come back as one command at the exported revision, and
 * the reducer applies it like any other collaborator's.
 */
val FigmaRoundTripTest by testSuite {
  test("an untouched frame changes nothing") {
    val result = reconcile(scene.asSnapshot())
    assertNull(result.command)
  }

  test("a designer's edits land on the same nodes") {
    val edited =
      scene.root
        .edit("figma-10-13") { pay ->
          pay.copy(
            instance =
              pay.instance!!.copy(
                properties = pay.instance!!.properties + ("Label text" to JsonPrimitive("Pay now")),
              ),
          )
        }
        .edit("figma-10-2") { it.copy(text = it.text!!.copy(characters = "Your order")) }
        .edit("figma-10-3") { it.copy(layout = it.layout!!.copy(itemSpacing = 24.0)) }
        .edit("figma-10-8") { box ->
          box.copy(
            instance =
              box.instance!!.copy(
                properties = box.instance!!.properties + ("Type" to JsonPrimitive("Unselected")),
              ),
          )
        }
        .let { root ->
          // Delete the divider, move the promo to the end, and add a footnote after the title.
          val children = root.children.toMutableList()
          children.removeAll { it.id == "figma-10-6" }
          val promo = children.first { it.id == "figma-10-10" }
          children.remove(promo)
          children += promo
          children.add(
            1,
            FigmaSnapshotNode(
              id = "20:1",
              type = "TEXT",
              name = "Footnote",
              sizing = FigmaSizing(FigmaSizing.HUG, FigmaSizing.HUG),
              text = FigmaText(characters = "Prices include tax", style = "M3/body/small"),
            ),
          )
          root.copy(children = children)
        }

    val command = checkNotNull(reconcile(FigmaSnapshot(root = edited)).command)
    assertEquals(base.revision, command.baseRevision)

    val applied = applyFigmaRoundTrip(base, command)
    val document = applied.document
    assertEquals("Pay now", document.text("figma-10-13-label"))
    assertEquals("Your order", document.text("figma-10-2"))
    assertEquals("24.0", document.value("figma-10-3", "horizontalSpacingDp"))
    assertEquals("false", document.value("figma-10-8", "checked"))
    assertTrue("figma-10-6" !in document.nodes)
    val children = document.nodes.getValue("figma-10-1").slots.getValue("children")
    assertEquals("figma-10-10", children.last())
    assertEquals(listOf("figma-10-2", "figma-20-1"), children.take(2))
    assertEquals("Prices include tax", document.text("figma-20-1"))
    assertEquals(emptyList(), CapabilityValidator(catalog).validate(document).issues)
  }

  /**
   * The same scene built in a real Figma file by the design-parity plugin, read back untouched and
   * after edits. Figma's own additions (a size for every styled text, black for unfilled text,
   * fixed sizes for frames without auto layout) must not read as edits.
   */
  test("a frame read back from real Figma changes nothing until a designer edits it") {
    val built = FigmaScene.parse(resource("/figma/checkout-scene-v1.json"))
    assertEquals(base.id to base.revision, built.designId to built.revision)
    fun fromFigma(name: String) =
      roundTrip.reconcile(
        base,
        built,
        FigmaSnapshot.parse(resource("/figma/checkout-figma-$name-v1.json")),
        "figma",
        "plugin",
        "figma-$name",
      )

    assertNull(fromFigma("untouched").command)

    val command = checkNotNull(fromFigma("edited").command)
    assertEquals(
      listOf(
        "insertNode figma-4-16",
        "moveNode figma-10-10",
        "setProperty figma-10-2 text",
        "setProperty figma-10-3 horizontalSpacingDp",
        "setProperty figma-10-13-label text",
        "deleteNode figma-10-6",
      ),
      command.operations.map { it.describe() },
    )
    val document = applyFigmaRoundTrip(base, command).document
    assertEquals("Your order", document.text("figma-10-2"))
    assertEquals("Pay now", document.text("figma-10-13-label"))
    assertEquals("Prices include tax", document.text("figma-4-16"))
    assertEquals(
      listOf(
        "figma-10-2",
        "figma-4-16",
        "figma-10-3",
        "figma-10-7",
        "figma-10-11",
        "figma-10-12",
        "figma-10-13",
        "figma-10-10",
      ),
      document.nodes.getValue("figma-10-1").slots.getValue("children"),
    )
    assertEquals(emptyList(), CapabilityValidator(catalog).validate(document).issues)
  }

  test("a modifier Figma cannot express keeps its place in the chain") {
    val root = base.nodes.getValue("figma-10-1")
    val faded =
      base.copy(
        nodes =
          base.nodes +
            ("figma-10-1" to
              root.copy(
                modifiers =
                  JsonArray(
                    root.modifiers +
                      buildJsonObject {
                        put("type", "alpha")
                        put("alpha", 0.5)
                      },
                  ),
              )),
      )
    val fadedScene = FigmaSceneExporter(map).export(faded)
    val edited =
      fadedScene.root.copy(
        layout = fadedScene.root.layout!!.copy(padding = FigmaPadding(8.0, 8.0, 8.0, 8.0)),
      )
    val command =
      checkNotNull(
        roundTrip
          .reconcile(faded, fadedScene, FigmaSnapshot(root = edited), "figma", "plugin", "rt-1")
          .command,
      )
    val modifiers =
      command.operations.filterIsInstance<DesignOperation.SetModifiers>().single().modifiers
    assertEquals(
      listOf("fillMaxSize", "background", "padding", "alpha"),
      modifiers.map { it.jsonObject.optionalString("type") },
    )
    assertEquals("8", modifiers[2].jsonObject["startDp"]?.jsonPrimitive?.content)
  }

  test("an edit the design has overtaken is applied with a conflict notice") {
    val concurrent =
      DesignCommand(
        designId = base.id,
        operationId = "browser-edit",
        actorId = "someone",
        clientId = "browser",
        baseRevision = base.revision,
        operations =
          listOf(
            DesignOperation.SetProperty(
              "figma-10-2",
              "text",
              buildJsonObject {
                put("type", "string")
                put("value", "Basket")
              },
            ),
          ),
      )
    val first =
      CollaborationReducer.apply(CollaborationState(base), concurrent, properties, documents)
    assertIs<CommandOutcome.Accepted>(first.outcome)

    val edited =
      scene.root.edit("figma-10-2") { it.copy(text = it.text!!.copy(characters = "Your order")) }
    val command = checkNotNull(reconcile(FigmaSnapshot(root = edited)).command)
    val second = CollaborationReducer.apply(first.state, command, properties, documents)
    val outcome = assertIs<CommandOutcome.Accepted>(second.outcome)
    assertTrue(outcome.conflicts.any { it.nodeId == "figma-10-2" }, outcome.toString())
    assertEquals("Your order", second.state.document.text("figma-10-2"))
  }

  test("a child moved out of a container a designer then deleted survives") {
    val gift = scene.root.children.single { it.id == "figma-10-7" }.children.last()
    val edited =
      scene.root.copy(children = scene.root.children.filterNot { it.id == "figma-10-7" } + gift)
    val command = checkNotNull(reconcile(FigmaSnapshot(root = edited)).command)
    assertEquals(
      // Filling a Row's width is a weight; filling the Column's is fillMaxWidth.
      listOf("moveNode figma-10-9", "setModifiers figma-10-9", "deleteNode figma-10-7"),
      command.operations.map { it.describe() },
    )
    val document = applyFigmaRoundTrip(base, command).document
    assertTrue("figma-10-7" !in document.nodes)
    assertEquals(
      "figma-10-9",
      document.nodes.getValue("figma-10-1").slots.getValue("children").last(),
    )
  }

  test("deletions against a design that has moved on are held back for the current revision") {
    val concurrent =
      DesignCommand(
        designId = base.id,
        operationId = "browser-edit",
        actorId = "someone",
        clientId = "browser",
        baseRevision = base.revision,
        operations =
          listOf(
            DesignOperation.SetProperty(
              "figma-10-5",
              "text",
              buildJsonObject {
                put("type", "string")
                put("value", "$40.00")
              },
            ),
          ),
      )
    val moved =
      CollaborationReducer.apply(CollaborationState(base), concurrent, properties, documents)
    val current = moved.state.document
    val edited =
      scene.root
        .edit("figma-10-2") { it.copy(text = it.text!!.copy(characters = "Your order")) }
        .let { root -> root.copy(children = root.children.filterNot { it.id == "figma-10-6" }) }
    val result =
      roundTrip.reconcile(current, scene, FigmaSnapshot(root = edited), "figma", "plugin", "rt")
    val command = checkNotNull(result.command)
    assertTrue(command.operations.none { it is DesignOperation.DeleteNode })
    assertEquals(listOf("deleteNode figma-10-6"), result.deletions.map { it.describe() })

    val edits = CollaborationReducer.apply(moved.state, command, properties, documents)
    assertIs<CommandOutcome.Accepted>(edits.outcome, edits.outcome.toString())
    val deletions =
      checkNotNull(
        result.deletionCommand(
          current.id,
          edits.state.document.revision,
          "figma",
          "plugin",
          "rt-deletions",
        ),
      )
    val done = CollaborationReducer.apply(edits.state, deletions, properties, documents)
    assertIs<CommandOutcome.Accepted>(done.outcome, done.outcome.toString())
    assertTrue("figma-10-6" !in done.state.document.nodes)
    assertEquals("Your order", done.state.document.text("figma-10-2"))
    assertEquals("$40.00", done.state.document.text("figma-10-5"))
  }

  test("a frame from another design is refused") {
    val foreign = scene.root.copy(stamp = scene.root.stamp!!.copy(designId = "someone-else"))
    val refused = runCatching { reconcile(FigmaSnapshot(root = foreign)) }
    assertTrue(refused.isFailure)
  }
}

private val catalog by lazy {
  CapabilityCatalogParser.parse(resource("/m3-catalog-capabilities-v1.json"))
}

private val map by lazy {
  FigmaComponentMap.parse(resource("/m3-catalog-figma-map-v1.json"))
}

private val roundTrip by lazy {
  FigmaRoundTrip(catalog, map)
}

private val properties by lazy {
  CapabilityPropertyWriteValidator(CapabilityValidator(catalog))
}

private val documents by lazy {
  CapabilityDocumentWriteValidator(CapabilityValidator(catalog))
}

private val base: UiBuilderDocument by lazy {
  UiBuilderReducer.replay(
      FigmaSnapshotImporter(catalog, map)
        .import(FigmaSnapshot.parse(resource("/figma/checkout-snapshot-v1.json")), "checkout")
        .operations,
    )
    .document
}

private val scene by lazy {
  FigmaSceneExporter(map).export(base)
}

private fun DesignOperation.describe(): String =
  when (this) {
    is DesignOperation.DeleteNode -> "deleteNode $nodeId"
    is DesignOperation.InsertNode -> "insertNode ${node.id}"
    is DesignOperation.MoveNode -> "moveNode $nodeId"
    is DesignOperation.SetProperty -> "setProperty $nodeId $property"
    is DesignOperation.RemoveNodeProperty -> "removeNodeProperty $nodeId $property"
    is DesignOperation.SetModifiers -> "setModifiers $nodeId"
    else -> toString()
  }

private fun reconcile(snapshot: FigmaSnapshot) =
  roundTrip.reconcile(base, scene, snapshot, "figma", "plugin", "round-trip-1")

private fun applyFigmaRoundTrip(
  document: UiBuilderDocument,
  command: DesignCommand,
): CollaborationState {
  val application =
    CollaborationReducer.apply(CollaborationState(document), command, properties, documents)
  assertIs<CommandOutcome.Accepted>(application.outcome, application.outcome.toString())
  return application.state
}

private fun FigmaSnapshotNode.edit(
  id: String,
  change: (FigmaSnapshotNode) -> FigmaSnapshotNode,
): FigmaSnapshotNode =
  if (this.id == id) change(this) else copy(children = children.map { it.edit(id, change) })

private fun UiBuilderDocument.value(id: String, property: String): String? =
  (nodes.getValue(id).properties[property] as? JsonObject)?.get("value")?.jsonPrimitive?.content

private fun UiBuilderDocument.text(id: String): String? = value(id, "text")

private fun resource(path: String): String =
  checkNotNull(object {}.javaClass.getResource(path)) { "missing resource $path" }.readText()
