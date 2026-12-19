package ee.schimke.composeai.uibuilder.export

import ee.schimke.composeai.discovery.ComponentRecordFile
import ee.schimke.composeai.discovery.ScreenGenerator
import ee.schimke.composeai.uibuilder.protocol.DesignDocumentV1
import java.io.File
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * m3-catalog's builder asks for `m3/search-bar`'s `expanded`, from the older `SearchBar(inputField,
 * expanded, onExpandedChange, …)`. Its record carries only the overload its preview calls,
 * `SearchBar(state, inputField, …)`. Without a translation every search bar refused with
 * "`SearchBar` has no parameter `expanded`", and the four Google tablet designs on ui.coo.ee could
 * not export. The committed published pair is the same mismatch.
 */
class SearchBarStateExportTest {
  private val json = Json { ignoreUnknownKeys = true }

  private val root =
    generateSequence(File(".").absoluteFile) { it.parentFile }
      .first { File(it, "docs/design/fixtures/ui-builder/m3-catalog-record-v1.json").isFile }

  private fun fixture(name: String) = File(root, "docs/design/fixtures/ui-builder/$name").readText()

  /** The record as the server serves it: each component under the builder ids that name it. */
  private val record: ComponentRecordFile = run {
    val published = json.parseToJsonElement(fixture("m3-catalog-published-v1.json")).jsonObject
    val builderIds =
      published
        .getValue("statusSemantics")
        .jsonObject
        .getValue("components")
        .jsonObject
        .entries
        .mapNotNull { (id, entry) ->
          ((entry as? JsonObject)?.get("record")?.jsonPrimitive?.content)?.let { it to id }
        }
        .groupBy({ it.first }, { it.second })
    val m3 = json.decodeFromString<ComponentRecordFile>(fixture("m3-catalog-record-v1.json"))
    val foundation =
      json.decodeFromString<ComponentRecordFile>(fixture("compose-foundation-components-v1.json"))
    val rekeyed =
      m3.components.mapNotNull { component ->
        builderIds[component.canonicalId]?.let { ids ->
          component.newBuilder().also { it.componentIds = ids }.build()
        }
      }
    m3.newBuilder().also { it.components = rekeyed + foundation.components }.build()
  }

  /**
   * The bar alone: the committed record's `SearchBarDefaults.InputField` predates the generator
   * calling an object's member through the object, so a field here would refuse for that.
   */
  private fun document(expanded: Boolean) =
    json.decodeFromString<DesignDocumentV1>(
      """
      {
        "schema": "compose-ui-builder-document/v1-candidate",
        "id": "search", "title": "Search", "revision": 0,
        "catalogPin": {"systemId": "m3-catalog", "catalogRevision": "candidate",
          "capabilityDigest": "candidate", "nativeRuntimeId": "candidate"},
        "environment": {"widthDp": 1280, "heightDp": 800, "density": 1.0, "theme": "light",
          "locale": "en-US", "fontScale": 1.0, "layoutDirection": "ltr"},
        "roots": ["search"],
        "nodes": {
          "search": {"id": "search", "componentId": "m3/search-bar",
            "properties": {"expanded": {"type": "bool", "value": $expanded}},
            "modifiers": [{"type": "fillMaxWidth"}], "slots": {}}
        }
      }
      """,
    )

  @Test
  fun `the record's SearchBar has no expanded, so this test is about the mismatch`() {
    val searchBar = record.components.single { "m3/search-bar" in it.componentIds }
    val parameters = searchBar.parameters.map { it.name }
    assertTrue("state" in parameters && "expanded" !in parameters, parameters.toString())
  }

  @Test
  fun `a collapsed search bar is called with a collapsed SearchBarState`() {
    val outcome = ScreenExportGate.export(document(expanded = false), record)
    val emitted =
      assertIs<ScreenExportGate.Outcome.Emitted>(
        outcome,
        (outcome as? ScreenExportGate.Outcome.Refused)?.reasons.toString(),
      )
    assertTrue(
      "SearchBar(state = rememberSearchBarState(initialValue = SearchBarValue.Collapsed)" in
        emitted.source,
      emitted.source,
    )
  }

  @Test
  fun `an expanded search bar is refused for what it would draw, not for a missing parameter`() {
    val refused =
      assertIs<ScreenExportGate.Outcome.Refused>(
        ScreenExportGate.export(document(expanded = true), record),
      )
    assertTrue(
      refused.reasons.any { "an expanded `SearchBar` cannot be written" in it } &&
        refused.reasons.none { "has no parameter `expanded`" in it },
      refused.reasons.toString(),
    )
  }

  @Test
  fun `a record whose SearchBar still takes expanded is written as before`() {
    val frozen =
      json.decodeFromString<ComponentRecordFile>(fixture("m3-catalog-components-v1.json"))
    assertTrue(!SearchBarStateOverload.appliesTo(frozen), "the frozen record was adapted")
    assertTrue(SearchBarStateOverload.appliesTo(record), "the published record was not adapted")
  }

  /** The server's lane for a catalog with no export projections: project, then generate. */
  @Test
  fun `projecting then generating directly writes the state overload once forRecord runs`() {
    val projected =
      assertIs<ScreenDocumentProjection.Outcome.Projected>(
        ScreenDocumentProjection.project(document(expanded = false)),
      )
    val adapted = assertIs<ScreenDocumentProjection.Outcome.Projected>(projected.forRecord(record))
    val generated =
      ScreenGenerator.generate(
        adapted.document,
        adapted.resolvable(record.callableAliases()),
        ScreenExportGate.PACKAGE_NAME,
        ScreenExportGate.EXPRESSION_PACKAGES,
      )
    val emitted =
      assertIs<ScreenGenerator.Result.Emitted>(
        generated,
        (generated as? ScreenGenerator.Result.Refused)?.reasons.toString(),
      )
    assertTrue("rememberSearchBarState(initialValue = SearchBarValue.Collapsed)" in emitted.source)
    val unadapted =
      ScreenGenerator.generate(
        projected.document,
        projected.resolvable(record.callableAliases()),
        ScreenExportGate.PACKAGE_NAME,
        ScreenExportGate.EXPRESSION_PACKAGES,
      )
    assertIs<ScreenGenerator.Result.Refused>(unadapted, "the lane without forRecord now passes")
  }
}
