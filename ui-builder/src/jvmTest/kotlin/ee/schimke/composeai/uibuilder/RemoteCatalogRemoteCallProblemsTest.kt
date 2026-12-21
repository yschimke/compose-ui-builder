package ee.schimke.composeai.uibuilder

import ee.schimke.composeai.uibuilder.codegen.CapabilityComposeCodeExporter
import ee.schimke.composeai.uibuilder.editor.EditorGeneratedCode
import ee.schimke.composeai.uibuilder.editor.UiBuilderEditorReducer
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject

/**
 * A Remote Compose catalog's design is Remote Kotlin from its root, so a `remoteCall` modifier on a
 * dashboard-card-shaped root (no widget container or inline host above it) is a `RemoteModifier`
 * call the export writes, not a Compose modifier the Issues panel refuses.
 *
 * The ha-cards garage door: the door rotates open through `graphicsLayer` `rotationX`, selected by
 * a bool state. The Code pane wrote it while the panel said `UNSUPPORTED_CODE_MODIFIER No Compose
 * emitter exists for modifier remoteCall`.
 */
class RemoteCatalogRemoteCallProblemsTest {
  private val catalog = SyntheticCatalogs.remote
  private val document = decodeProductionRendererDocument(DOCUMENT)

  @Test
  fun `a remoteCall in a Remote catalog's design is the Remote export's, not a refusal`() {
    val reducer = UiBuilderEditorReducer(catalog)

    val code = assertIs<EditorGeneratedCode.Source>(reducer.generatedCode(document)).kotlin
    assertContains(code, ".graphicsLayer(rotationX = open.select(86.rf, 0.rf)")
    assertContains(code, "import androidx.compose.remote.creation.compose.modifier.graphicsLayer")

    val problems = reducer.problems(document)
    assertTrue(problems.none { it.blocking }, problems.toString())
    // Read as Remote from the root, the per-node pass is the Remote export's; the document-level
    // one is still this exporter's.
    val remote = CapabilityComposeCodeExporter.diagnose(document, catalog, remoteRoots = true)
    assertTrue(remote.isEmpty(), remote.toString())
  }

  @Test
  fun `the Compose exporter's own gate still refuses what it cannot write`() {
    // `export` writes Compose source, which has no `remoteCall`: its gate keeps the Compose reading
    // whatever the catalog, so it never emits Remote vocabulary as Compose calls.
    val gate = CapabilityComposeCodeExporter.diagnose(document, catalog)
    assertTrue(
      gate.any { it.code == "UNSUPPORTED_CODE_MODIFIER" && it.nodeId == "door" },
      gate.toString(),
    )
    assertNull(CapabilityComposeCodeExporter.export(document, catalog).source)

    // And a Compose catalog's panel still names the gap: nothing there writes a Remote call.
    val mobile = catalog.copy(statusSemantics = JsonObject(catalog.statusSemantics - "platform"))
    val problems = UiBuilderEditorReducer(mobile).problems(document)
    assertTrue(problems.any { it.code == "UNSUPPORTED_CODE_MODIFIER" }, problems.toString())
  }

  private companion object {
    val DOCUMENT =
      """
      {"schema":"compose-ui-builder-document/v1-candidate","id":"garage","title":"Garage",
       "revision":1,
       "catalogPin":{"systemId":"remote-m3","catalogRevision":"wear-widget-scaffolds-v1",
         "capabilityDigest":"candidate","nativeRuntimeId":"candidate"},
       "environment":{"widthDp":360,"heightDp":200,"density":2.0,"theme":"dark",
         "locale":"en-US","fontScale":1.0,"layoutDirection":"ltr"},
       "stateVariables":{
         "open":{"type":"value","valueType":"bool","initialValue":true,
           "nullable":false,"persistence":"preview"}},
       "roots":["card"],
       "nodes":{
        "card":{"id":"card","componentId":"layout/box",
          "properties":{},"modifiers":[{"type":"fillMaxSize"}],
          "slots":{"children":["door"]},"eventBindings":{}},
        "door":{"id":"door","componentId":"layout/box",
          "properties":{},
          "modifiers":[
            {"type":"size","widthDp":120,"heightDp":90},
            {"type":"remoteCall","name":"graphicsLayer","args":{
              "rotationX":{"type":"expr","op":"select","args":[
                {"type":"state","variable":"open"},
                {"type":"float","value":86},{"type":"float","value":0}]},
              "transformOriginY":{"type":"float","value":0},
              "cameraDistance":{"type":"float","value":12}}}],
          "slots":{},"eventBindings":{}}}}
      """
        .trimIndent()
  }
}
