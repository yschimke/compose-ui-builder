package ee.schimke.composeai.uibuilder.export

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Declared Remote JSON lowerings for catalog components: what [RemoteDocumentJsonExporter] writes
 * for a component it cannot call, because the component's library is not on the exporting host.
 *
 * A recipe restates what the real component writes, in authoring JSON, and belongs to the catalog
 * that owns the component: the catalog proves it against that component and publishes the book in
 * its policy, which reaches the builder as `statusSemantics.remoteJson` ([of]). The builder ships
 * none of its own (`docs/design/REMOTE_JSON_RECIPES.md`).
 *
 * A recipe's `body` is an authoring JSON template. Strings may hold `{{color:<key>}}` (the resource
 * name of one of the book's `colors`, declared on use), `{{local:<name>}}` (a name unique to this
 * instance) and `{{fraction:<property>}}` (a Boolean property as a 0..1 float expression). An
 * object with one of these keys is replaced by its value:
 * - `$dp`: a length, or a float expression, in dp, scaled to the document's pixels.
 * - `$text`: a string property, as a literal or a `@state` reference.
 * - `$int`: an integer literal property, else `default`.
 * - `$fraction`: a Boolean property, as `1`/`0` or a `@state` reference (a `colorTween` fraction).
 * - `$context`: a value an enclosing recipe's slot provides, else `default`; dropped when neither.
 * - `$switch`: the `cases` entry an enum property names, else the `default` case.
 *
 * In an array, `{"$slot": name}` is the slot's lowered children, `{"$modifiers": "authored"}` the
 * node's own modifiers and `{"$event": name}` its `onClick` when that event has actions. In an
 * object, `"$spread"` merges the object its template yields. Keys whose value is dropped are
 * omitted. `declare` holds root operations each instance writes before the layout, such as the
 * `colorTween`s of `compose-preview-state-v1`.
 */
class RemoteJsonRecipeBook(source: JsonObject) {
  class Color(val name: String, val value: String)

  /**
   * One component's lowering.
   *
   * @property properties the authored properties it reads, by kind (`string`, `enum`, `int`,
   *   `bool`); any other property is refused.
   * @property slots each slot's `axis` (`row` or `column`, for a child's `weight`), the `context`
   *   it gives its children, and `empty` when content there has no recipe evidence yet.
   * @property events the events it maps to `onClick`; `writesBack` names the property a change
   *   writes back to, as the Remote Kotlin export does.
   */
  class Recipe(
    val componentId: String,
    val component: String,
    val properties: Map<String, String>,
    val slots: Map<String, JsonObject>,
    val events: Map<String, JsonObject>,
    val declare: List<JsonElement>,
    val body: JsonObject,
  )

  val schema: String = (source["schema"] as? JsonPrimitive)?.contentOrNull.orEmpty()

  val colors: Map<String, Color> =
    (source["colors"] as? JsonObject).orEmpty().mapValues { (key, value) ->
      val color = value.jsonObject
      Color(
        requireNotNull((color["name"] as? JsonPrimitive)?.contentOrNull) { "colors.$key.name" },
        requireNotNull((color["value"] as? JsonPrimitive)?.contentOrNull) { "colors.$key.value" },
      )
    }

  val recipes: Map<String, Recipe> =
    (source["recipes"] as? JsonObject).orEmpty().mapValues { (id, value) ->
      val recipe = value.jsonObject
      fun objects(key: String) =
        (recipe[key] as? JsonObject).orEmpty().mapValues {
          it.value as? JsonObject ?: JsonObject(emptyMap())
        }
      Recipe(
        componentId = id,
        component = (recipe["component"] as? JsonPrimitive)?.contentOrNull ?: id,
        properties =
          (recipe["properties"] as? JsonObject).orEmpty().mapValues {
            requireNotNull((it.value as? JsonPrimitive)?.contentOrNull) {
              "recipes.$id.properties.${it.key}"
            }
          },
        slots = objects("slots"),
        events = objects("events"),
        declare = (recipe["declare"] as? JsonArray).orEmpty(),
        body = requireNotNull(recipe["body"] as? JsonObject) { "recipes.$id.body" },
      )
    }

  init {
    require(schema == SCHEMA) { "expected a $SCHEMA recipe book, got '$schema'" }
  }

  operator fun get(componentId: String): Recipe? = recipes[componentId]

  companion object {
    const val SCHEMA = "compose-ui-builder-remote-json-recipes/v1"

    val EMPTY: RemoteJsonRecipeBook =
      RemoteJsonRecipeBook(JsonObject(mapOf("schema" to JsonPrimitive(SCHEMA))))

    /** The `statusSemantics` key a catalog's book travels under. */
    const val STATUS_SEMANTICS_KEY = "remoteJson"

    fun parse(text: String): RemoteJsonRecipeBook =
      RemoteJsonRecipeBook(Json.parseToJsonElement(text).jsonObject)

    /**
     * The book a served catalog declares, or [EMPTY] when it declares none. Throws
     * [IllegalArgumentException] for a malformed one.
     */
    fun of(statusSemantics: JsonObject): RemoteJsonRecipeBook =
      when (val declared = statusSemantics[STATUS_SEMANTICS_KEY]) {
        null,
        JsonNull -> EMPTY
        is JsonObject -> RemoteJsonRecipeBook(declared)
        else -> throw IllegalArgumentException("$STATUS_SEMANTICS_KEY is not an object")
      }
  }
}
