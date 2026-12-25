package ee.schimke.composeai.uibuilder.export

import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.discovery.ComponentOrigin
import ee.schimke.composeai.discovery.ComponentRecord
import ee.schimke.composeai.discovery.ComponentSymbol
import ee.schimke.composeai.discovery.TargetParameter
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * A text size crosses into Remote Compose as `<Int>.rsp`, or not at all: since `fontSize` is an
 * authorable `number`, the emitter must write it or refuse it by name. `22.rsp` itself is compiled
 * in the publishing repository's value vocabulary probe.
 */
val RemoteTextUnitExportTest by testSuite {
  testFixture {
    object {
        fun requireExperimentalBuild() {
          org.junit.jupiter.api.Assumptions.assumeTrue(
            UiBuilderBuildFeatures.remoteCompose,
            "Enable with -PuiBuilderRemoteCompose=true",
          )
        }
      }
      .apply { requireExperimentalBuild() }
  } asContextForEach
    {
      test("a whole text size is written as rsp") {
        val refusals = mutableListOf<String>()
        val emitter = emitter(size = 22, refusals = refusals)

        val source = emitter.emit("label", 1).joinToString("\n")

        assertTrue(refusals.isEmpty(), refusals.toString())
        assertContains(source, "fontSize = 22.rsp")
        assertContains(
          emitter.imports(null),
          "androidx.compose.remote.creation.compose.state.rsp",
          "the spelling only compiles with its extension imported",
        )
      }

      /** Rounding would be this generator choosing a size the author did not. */
      test("a fractional text size is refused rather than rounded") {
        val refusals = mutableListOf<String>()

        val source = emitter(size = 14.5, refusals = refusals).emit("label", 1).joinToString("\n")

        assertFalse("rsp" in source, source)
        assertEquals(1, refusals.size, refusals.toString())
        assertTrue(refusals.single().contains("`<Int>.rsp`"), refusals.single())
        assertTrue(refusals.single().contains("14.5"), refusals.single())
      }
    }
}

private fun emitter(size: Number, refusals: MutableList<String>): RemoteContentEmitter =
  RemoteContentEmitter(
    document(size),
    refusals,
    components = mapOf("catalog/text" to record),
  )

private fun document(size: Number): UiBuilderDocument {
  val label =
    UiBuilderNode(
      "label",
      "catalog/text",
      properties =
        buildJsonObject {
          putJsonObject("text") {
            put("type", "string")
            put("value", "Discover Weekly")
          }
          putJsonObject("fontSize") {
            put("type", if (size is Int) "int" else "float")
            put("value", size)
          }
        },
    )
  return UiBuilderDocument(
    schema = "ui-builder-design-v1",
    id = "sized",
    title = "Sized",
    revision = 1,
    catalogPin = JsonObject(emptyMap()),
    environment = JsonObject(emptyMap()),
    stateVariables = JsonObject(emptyMap()),
    roots = listOf("label"),
    nodes = mapOf("label" to label),
  )
}

/** `RemoteText`'s shape, as the published record states it. */
private val record =
  ComponentRecord.Builder(
      canonicalId = "catalog/text",
      symbol =
        ComponentSymbol.Builder(
            jvmOwner = "example.RemoteTextKt",
            callable = "example.RemoteText",
            name = "RemoteText",
            origin = ComponentOrigin.LIBRARY,
          )
          .build(),
    )
    .also { builder_ ->
      builder_.componentIds = emptyList()
      builder_.parameters =
        listOf(
          TargetParameter.Builder(name = "text", type = "RemoteString")
            .also { b ->
              b.typeFqn = "androidx.compose.remote.creation.compose.state.RemoteString"
            }
            .build(),
          TargetParameter.Builder(name = "fontSize", type = "RemoteTextUnit")
            .also { b ->
              b.typeFqn = "androidx.compose.remote.creation.compose.state.RemoteTextUnit"
              b.hasDefault = true
            }
            .build(),
        )
      builder_.slots = emptyList()
      builder_.signatureKnown = true
    }
    .build()
