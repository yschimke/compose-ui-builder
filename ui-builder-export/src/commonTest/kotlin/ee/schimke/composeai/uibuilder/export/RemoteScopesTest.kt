package ee.schimke.composeai.uibuilder.export

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * The three-scope tree from the design docs, asserted node by node:
 * ```
 * Column → Text → Remote Compose → RemoteColumn → Text
 *                                              → Custom("field") → Text
 *                                              → Text
 *                              → Text
 * ```
 *
 * Every `m3/text` is the same component; only its position decides the vocabulary.
 */
class RemoteScopesTest {

  @Test
  fun `scope switches on at inline content and back off inside a custom component`() {
    val scopes = RemoteScopes.of(threeScopeDocument())

    assertFalse(scopes.isRemote("screen"), "the enclosing column is Compose")
    assertFalse(scopes.isRemote("intro"), "a sibling above the remote content is Compose")
    assertFalse(scopes.isRemote("outro"), "and so is one below it")
    // The host node itself is not remote: it is the boundary, and a mobile screen is what holds it.
    assertFalse(scopes.isRemote("remote"), "the inline node is the switch, not the switched")
    assertTrue(scopes.isRemote("remoteColumn"), "its body is")
    assertTrue(scopes.isRemote("remoteLabel"), "and so is everything under it")
    assertTrue(scopes.isRemote("custom"), "the custom component is an operation in the document")
    assertFalse(scopes.isRemote("field"), "what fills it is host content again")
  }

  @Test
  fun `a widget body is remote without anything saying so`() {
    val widget =
      document(
        roots = listOf("widget"),
        nodes =
          listOf(
            node("widget", WearWidgetScaffoldSize.Small.componentId, "content" to listOf("body")),
            node("body", "layout/column", "children" to listOf("label")),
            node("label", "m3/text"),
          ),
      )
    val scopes = RemoteScopes.of(widget)

    assertFalse(scopes.isRemote("widget"), "the container is the host frame, which is erased")
    assertTrue(scopes.isRemote("body"))
    assertTrue(scopes.isRemote("label"))
  }

  @Test
  fun `a Remote catalog's design is remote from its roots until a custom component`() {
    val card =
      document(
        roots = listOf("card"),
        nodes =
          listOf(
            node("card", "layout/box", "children" to listOf("door", "custom")),
            node("door", "layout/box"),
            node("custom", REMOTE_COMPOSE_CUSTOM_COMPONENT_ID, "content" to listOf("field")),
            node("field", "m3/text"),
          ),
      )
    val scopes = RemoteScopes.of(card, rootsRemote = true)

    assertTrue(scopes.isRemote("card"), "no host marks the switch: the root is already remote")
    assertTrue(scopes.isRemote("door"))
    assertTrue(scopes.isRemote("custom"))
    assertFalse(scopes.isRemote("field"), "a custom component's content is host content again")
    assertTrue(RemoteScopes.of(card).isEmpty, "and a Compose catalog's same design has none")
  }

  @Test
  fun `a design with no remote content has no remote scope`() {
    val plain =
      document(
        roots = listOf("screen"),
        nodes =
          listOf(
            node("screen", "layout/column", "children" to listOf("intro")),
            node("intro", "m3/text"),
          ),
      )
    assertTrue(RemoteScopes.of(plain).isEmpty)
  }

  @Test
  fun `a cycle is walked once rather than for ever`() {
    val looped =
      document(
        roots = listOf("a"),
        nodes =
          listOf(
            node("a", "layout/column", "children" to listOf("b")),
            node("b", "layout/column", "children" to listOf("a")),
          ),
      )
    // The export gate reports `GRAPH_CYCLE`; this only has to return, which is the whole assertion.
    assertTrue(RemoteScopes.of(looped).isEmpty)
  }

  @Test
  fun `the inline body generates a RemoteComposable function in the remote vocabulary`() {
    val result = InlineRemoteContentExporter.export(threeScopeDocument(), "remote")
    val emitted = result as? InlineRemoteContentExporter.Result.Emitted

    assertTrue(emitted != null, "the whole three-scope body writes: $result")
    // The custom component is the boundary the vocabulary crosses, and it writes as the operation
    // that carries it rather than as a refusal. What it does NOT write is the `field` text under
    // it: that is host content the application draws under this name, and a `@RemoteComposable`
    // body cannot call an application's composables.
    assertTrue("""RemoteCustomComponent(name = "field")""" in emitted.source, emitted.source)
    assertFalse("type here" in emitted.source, emitted.source)
    assertTrue(
      "import androidx.compose.remote.creation.compose.layout.RemoteCustomComponent" in
        emitted.source,
      emitted.source,
    )
  }

  @Test
  fun `a custom component reserves the bounds it declares`() {
    val sized =
      threeScopeDocument().let { design ->
        design.copy(
          nodes =
            design.nodes +
              ("custom" to
                design.nodes
                  .getValue("custom")
                  .copy(
                    properties =
                      buildJsonObject {
                        putJsonObject("name") {
                          put("type", "string")
                          put("value", "field")
                        }
                        putJsonObject("widthDp") {
                          put("type", "number")
                          put("value", 200)
                        }
                        putJsonObject("heightDp") {
                          put("type", "number")
                          put("value", 48)
                        }
                      },
                  )),
        )
      }

    val emitted =
      InlineRemoteContentExporter.export(sized, "remote")
        as InlineRemoteContentExporter.Result.Emitted

    // A player lays a custom component out from the document, which cannot measure content it does
    // not have, so the reserved box is the design's to state and it reaches the body as a size.
    assertTrue(
      """RemoteCustomComponent(name = "field", modifier = RemoteModifier.size(200.rdp, 48.rdp))""" in
        emitted.source,
      emitted.source,
    )
    assertTrue(
      "import androidx.compose.remote.creation.compose.modifier.size" in emitted.source,
      emitted.source,
    )
  }

  /** A name is the whole contract, so an unnamed hole is refused rather than emitted as `""`. */
  @Test
  fun `an unnamed custom component is refused by name`() {
    val unnamed =
      threeScopeDocument().let { design ->
        design.copy(
          nodes =
            design.nodes +
              ("custom" to
                design.nodes.getValue("custom").copy(properties = JsonObject(emptyMap()))),
        )
      }

    val refused =
      InlineRemoteContentExporter.export(unnamed, "remote")
        as InlineRemoteContentExporter.Result.Refused

    assertTrue(refused.reasons.any { "`custom` has no name" in it }, refused.reasons.toString())
  }

  @Test
  fun `an inline body without a custom component emits RemoteColumn and RemoteText`() {
    val design =
      document(
        roots = listOf("screen"),
        nodes =
          listOf(
            node("screen", "layout/column", "children" to listOf("remote")),
            node("remote", REMOTE_COMPOSE_INLINE_COMPONENT_ID, "content" to listOf("remoteColumn")),
            node("remoteColumn", "layout/column", "children" to listOf("remoteLabel")),
            text("remoteLabel", "Now playing"),
          ),
        title = "Player screen",
      )

    val emitted =
      InlineRemoteContentExporter.export(design, "remote", packageName = "generated.uibuilder")
        as InlineRemoteContentExporter.Result.Emitted

    assertEquals("PlayerScreenRemoteRemoteContent", emitted.functionName)
    assertTrue("package generated.uibuilder" in emitted.source, emitted.source)
    assertTrue("@RemoteComposable" in emitted.source, emitted.source)
    assertTrue("RemoteColumn {" in emitted.source, emitted.source)
    assertTrue("""RemoteText(text = "Now playing".rs)""" in emitted.source, emitted.source)
    // The Glance widget half of the import set belongs to a widget, not to content inside a screen.
    assertFalse("androidx.glance.wear" in emitted.source, emitted.source)
    assertTrue(
      "import androidx.compose.remote.creation.compose.layout.RemoteColumn" in emitted.source,
      emitted.source,
    )
  }

  @Test
  fun `only an inline node has a body to generate`() {
    val refused =
      InlineRemoteContentExporter.export(threeScopeDocument(), "screen")
        as InlineRemoteContentExporter.Result.Refused
    assertTrue(refused.reasons.single().contains("layout/column"), refused.reasons.toString())
  }

  private fun threeScopeDocument(): UiBuilderDocument =
    document(
      roots = listOf("screen"),
      nodes =
        listOf(
          node("screen", "layout/column", "children" to listOf("intro", "remote", "outro")),
          text("intro", "Library"),
          node("remote", REMOTE_COMPOSE_INLINE_COMPONENT_ID, "content" to listOf("remoteColumn")),
          node("remoteColumn", "layout/column", "children" to listOf("remoteLabel", "custom")),
          text("remoteLabel", "Search"),
          UiBuilderNode(
            id = "custom",
            componentId = REMOTE_COMPOSE_CUSTOM_COMPONENT_ID,
            properties =
              buildJsonObject {
                putJsonObject("name") {
                  put("type", "string")
                  put("value", "field")
                }
              },
            slots = mapOf("content" to listOf("field")),
          ),
          text("field", "type here"),
          text("outro", "Recently played"),
        ),
    )

  private fun text(id: String, value: String) =
    UiBuilderNode(
      id = id,
      componentId = "m3/text",
      properties =
        buildJsonObject {
          putJsonObject("text") {
            put("type", "string")
            put("value", value)
          }
        },
    )

  private fun node(id: String, componentId: String, vararg slots: Pair<String, List<String>>) =
    UiBuilderNode(id = id, componentId = componentId, slots = slots.toMap())

  private fun document(
    roots: List<String>,
    nodes: List<UiBuilderNode>,
    title: String = "Design",
  ) =
    UiBuilderDocument(
      schema = "compose-ui-builder-document/v1-candidate",
      id = "design",
      title = title,
      revision = 1,
      catalogPin = JsonObject(mapOf("systemId" to JsonPrimitive("m3-catalog"))),
      environment = JsonObject(emptyMap()),
      stateVariables = JsonObject(emptyMap()),
      roots = roots,
      nodes = nodes.associateBy { it.id },
    )
}
