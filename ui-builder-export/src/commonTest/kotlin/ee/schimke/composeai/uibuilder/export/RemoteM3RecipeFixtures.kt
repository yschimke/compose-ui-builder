package ee.schimke.composeai.uibuilder.export

import ee.schimke.composeai.uibuilder.REMOTE_JSON_RECIPES_FIXTURE
import kotlinx.serialization.json.*

/** A copy of the recipe book remote-m3-catalog publishes; see the fixture's `${'$'}comment`. */
internal val remoteJsonRecipesFixture: RemoteJsonRecipeBook by lazy {
  RemoteJsonRecipeBook.parse(REMOTE_JSON_RECIPES_FIXTURE)
}

private fun literal(type: String, value: JsonPrimitive) = buildJsonObject {
  put("type", type)
  put("value", value)
}

private fun stateRead(variable: String) = buildJsonObject {
  put("type", "state")
  put("variable", variable)
}

private fun fillMaxWidth() = buildJsonArray { add(buildJsonObject { put("type", "fillMaxWidth") }) }

private fun remoteM3Document(
  id: String,
  density: Int,
  widthDp: Int,
  heightDp: Int,
  stateVariables: JsonObject,
  nodes: List<UiBuilderNode>,
) =
  UiBuilderDocument(
    "ui-builder-design-v1",
    id,
    id,
    1,
    buildJsonObject { put("systemId", "remote-m3") },
    buildJsonObject {
      put("widthDp", widthDp)
      put("heightDp", heightDp)
      put("density", density)
    },
    stateVariables,
    listOf("root"),
    nodes.associateBy { it.id },
  )

/**
 * The card remote-m3-catalog's native capture writes (its `docs/REMOTE_JSON_RECIPES.md`): a
 * RemoteCard holding a column of three styled texts and a row with a RemoteSwitchButton labelled in
 * labelMedium. [checked] is a literal, or a read of `HA:light.kitchen.is_on` when [bound].
 */
internal fun remoteM3CaptureCard(
  density: Int = 1,
  checked: Boolean = true,
  bound: Boolean = false,
) =
  remoteM3Document(
    "capture-card",
    density,
    320,
    160,
    buildJsonObject {
      if (bound)
        putJsonObject("HA:light.kitchen.is_on") {
          put("valueType", "bool")
          put("initialValue", checked)
          put("persistence", "host")
        }
    },
    listOf(
      UiBuilderNode(
        "root",
        "remote-m3/remote-card",
        modifiers = fillMaxWidth(),
        slots = mapOf("content" to listOf("column")),
      ),
      UiBuilderNode(
        "column",
        "layout/column",
        slots = mapOf("children" to listOf("title", "name", "state", "row")),
      ),
      text("title", JsonPrimitive("Living room"), "titleLarge"),
      text("name", JsonPrimitive("Kitchen"), "titleMedium"),
      text("state", JsonPrimitive("On"), "bodyMedium"),
      UiBuilderNode(
        "row",
        "layout/row",
        properties =
          buildJsonObject { put("verticalAlignment", literal("enum", JsonPrimitive("center"))) },
        slots = mapOf("children" to listOf("switch")),
      ),
      UiBuilderNode(
        "switch",
        "remote-m3/remote-switch-button",
        properties =
          buildJsonObject {
            put(
              "checked",
              if (bound) stateRead("HA:light.kitchen.is_on")
              else literal("bool", JsonPrimitive(checked)),
            )
          },
        slots =
          mapOf("label" to listOf("label"), "icon" to emptyList(), "secondaryLabel" to emptyList()),
      ),
      text("label", JsonPrimitive("On"), "labelMedium"),
    ),
  )

private fun text(id: String, value: JsonPrimitive, style: String?, maxLines: Int? = null) =
  UiBuilderNode(
    id,
    "remote-m3/remote-text",
    properties =
      buildJsonObject {
        put("text", literal("string", value))
        style?.let { put("style", literal("enum", JsonPrimitive(it))) }
        maxLines?.let { put("maxLines", literal("int", JsonPrimitive(it))) }
      },
  )

private fun boundText(id: String, variable: String, style: String) =
  UiBuilderNode(
    id,
    "remote-m3/remote-text",
    properties =
      buildJsonObject {
        put("text", stateRead(variable))
        put("style", literal("enum", JsonPrimitive(style)))
        put("maxLines", literal("int", JsonPrimitive(1)))
      },
  )

/**
 * The shape homeassistant-remotecompose's design server seeds for an entities card: a remote-m3
 * card whose collapsible column holds the title and, per entity, a collapsible row of a weighted
 * name/state column and, for a toggleable one, a switch bound to its `is_on`.
 */
internal fun remoteM3SeededCard(density: Int = 2) =
  remoteM3Document(
    "seeded-card",
    density,
    360,
    224,
    buildJsonObject {
      fun state(name: String, kind: String, value: JsonPrimitive) =
        putJsonObject(name) {
          put("type", if (kind == "string") "text" else "value")
          put("valueType", kind)
          put("initialValue", value)
          put("persistence", "design")
        }
      state("card.title", "string", JsonPrimitive("Living room"))
      state("e0.name", "string", JsonPrimitive("Kitchen"))
      state("e0.state", "string", JsonPrimitive("On"))
      state("e0.is_on", "bool", JsonPrimitive(true))
      state("e1.name", "string", JsonPrimitive("Temperature"))
      state("e1.state", "string", JsonPrimitive("21.5 °C"))
      state("HA:sun.sun.elevation", "float", JsonPrimitive(12.5))
    },
    listOf(
      UiBuilderNode(
        "root",
        "remote-m3/remote-card",
        modifiers = fillMaxWidth(),
        slots = mapOf("content" to listOf("column")),
      ),
      UiBuilderNode(
        "column",
        "layout/collapsible-column",
        properties =
          buildJsonObject { put("verticalSpacingDp", literal("float", JsonPrimitive(8.0))) },
        modifiers = fillMaxWidth(),
        slots = mapOf("children" to listOf("title", "row0", "row1")),
      ),
      boundText("title", "card.title", "titleLarge"),
      UiBuilderNode(
        "row0",
        "layout/collapsible-row",
        properties =
          buildJsonObject {
            put("horizontalSpacingDp", literal("float", JsonPrimitive(12.0)))
            put("verticalAlignment", literal("enum", JsonPrimitive("center")))
          },
        modifiers = fillMaxWidth(),
        slots = mapOf("children" to listOf("text0", "switch0")),
      ),
      UiBuilderNode(
        "text0",
        "layout/column",
        properties = buildJsonObject { put("weight", literal("float", JsonPrimitive(1.0))) },
        slots = mapOf("children" to listOf("name0", "state0")),
      ),
      boundText("name0", "e0.name", "titleMedium"),
      boundText("state0", "e0.state", "bodyMedium"),
      UiBuilderNode(
        "switch0",
        "remote-m3/remote-switch-button",
        properties = buildJsonObject { put("checked", stateRead("e0.is_on")) },
        slots =
          mapOf(
            "label" to listOf("switch-label0"),
            "icon" to emptyList(),
            "secondaryLabel" to emptyList(),
          ),
      ),
      boundText("switch-label0", "e0.state", "labelMedium"),
      UiBuilderNode(
        "row1",
        "layout/collapsible-row",
        properties =
          buildJsonObject {
            put("horizontalSpacingDp", literal("float", JsonPrimitive(12.0)))
            put("verticalAlignment", literal("enum", JsonPrimitive("center")))
          },
        modifiers = fillMaxWidth(),
        slots = mapOf("children" to listOf("text1")),
      ),
      UiBuilderNode(
        "text1",
        "layout/column",
        properties = buildJsonObject { put("weight", literal("float", JsonPrimitive(1.0))) },
        slots = mapOf("children" to listOf("name1", "state1")),
      ),
      boundText("name1", "e1.name", "titleMedium"),
      boundText("state1", "e1.state", "bodyMedium"),
    ),
  )
