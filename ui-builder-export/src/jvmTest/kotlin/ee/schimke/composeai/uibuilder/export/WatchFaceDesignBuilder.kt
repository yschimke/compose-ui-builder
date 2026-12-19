package ee.schimke.composeai.uibuilder.export

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A `wff-watchface` design written by hand, as the editor would build one: a `wff/scene` root with
 * [content] (and [face], before the scene), and [nodes] by id. A property value is a literal: an
 * Int, a Double or a String.
 */
internal fun watchFaceDesign(
  content: List<String>,
  vararg nodes: UiBuilderNode,
  face: List<String> = emptyList(),
  wffVersion: Int = 2,
  assets: JsonObject = JsonObject(emptyMap()),
): UiBuilderDocument {
  val scene =
    wffNode(
      "scene",
      WatchFaceXmlExporter.SCENE,
      mapOf("wffVersion" to wffVersion),
      buildMap {
        put("content", content)
        if (face.isNotEmpty()) put(WatchFaceXmlExporter.FACE, face)
      },
    )
  return UiBuilderDocument(
    schema = "compose-ui-builder-document/v1-candidate",
    id = "hand-built",
    title = "Hand built",
    revision = 0,
    catalogPin =
      buildJsonObject {
        put("systemId", WatchFaceXmlExporter.CATALOG_SYSTEM_ID)
        put("catalogRevision", "wff-v1")
      },
    environment = JsonObject(emptyMap()),
    stateVariables = JsonObject(emptyMap()),
    roots = listOf("scene"),
    nodes = (listOf(scene) + nodes).associateBy { it.id },
    assets = assets,
  )
}

internal fun wffNode(
  id: String,
  component: String,
  properties: Map<String, Any> = emptyMap(),
  slots: Map<String, List<String>> = emptyMap(),
): UiBuilderNode =
  UiBuilderNode(
    id,
    component,
    JsonObject(properties.mapValues { (name, value) -> wffLiteral(name, value) }),
    slots = slots,
  )

internal fun wffLiteral(name: String, value: Any): JsonObject = buildJsonObject {
  when (value) {
    is Int -> {
      put("type", "int")
      put("value", value)
    }
    is Double -> {
      put("type", "float")
      put("value", value)
    }
    is Boolean -> {
      put("type", "bool")
      put("value", value)
    }
    else -> {
      put("type", if (PropertyValueKinds.isColour(name)) "color" else "string")
      put("value", JsonPrimitive(value.toString()))
    }
  }
}

/** The published `wff-watchface` catalog fixture's `statusSemantics`. */
internal val publishedStatusSemantics: JsonObject by lazy {
  val file =
    generateSequence(java.io.File("").absoluteFile) { it.parentFile }
      .map { java.io.File(it, "docs/design/fixtures/ui-builder/wff-watchface-published-v1.json") }
      .first { it.isFile }
  (kotlinx.serialization.json.Json.parseToJsonElement(file.readText()) as JsonObject)[
    "statusSemantics"]
    as JsonObject
}

/** The XML projection the published catalog fixture declares. */
internal val publishedProjection: XmlProjection by lazy {
  XmlProjection.from(publishedStatusSemantics)!!
}

/** Export options carrying the published catalog's projection. */
internal val projected = WatchFaceXmlExporter.Options(projection = publishedProjection)

/** The export of [document], or a failure naming every reason it was refused. */
internal fun exportedXml(
  document: UiBuilderDocument,
  options: WatchFaceXmlExporter.Options = projected,
): String =
  when (val result = WatchFaceXmlExporter.export(document, options)) {
    is WatchFaceXmlExporter.Result.Emitted -> result.xml
    is WatchFaceXmlExporter.Result.Refused -> error("refused: ${result.reasons}")
  }

/** Why the export of [document] is refused, joined; a failure when it is not. */
internal fun refusalOf(
  document: UiBuilderDocument,
  options: WatchFaceXmlExporter.Options = projected,
): String =
  when (val result = WatchFaceXmlExporter.export(document, options)) {
    is WatchFaceXmlExporter.Result.Refused -> result.reasons.joinToString("\n")
    is WatchFaceXmlExporter.Result.Emitted -> error("emitted:\n${result.xml}")
  }
