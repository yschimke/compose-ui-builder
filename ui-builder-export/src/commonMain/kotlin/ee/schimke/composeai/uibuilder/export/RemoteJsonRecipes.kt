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
 * A recipe's `body` is an authoring JSON template. Strings may hold placeholders:
 * - `{{color:<key>}}`: the resource name of one of the book's `colors`, declared on use.
 * - `{{local:<name>}}`: a name unique to this instance.
 * - `{{fraction:<property>}}`: a Boolean property as a 0..1 float expression.
 * - `{{number:<property>}}`: a number property's literal, or `@name` for a read of number state,
 *   for a float expression.
 * - `{{string:<property>}}`: a string property's literal text; `{{json:<property>}}` the same,
 *   escaped for the inside of a JSON string (a host action's payload).
 *
 * Any but `color` and `local` may end in `|<default>`, the text written when the property is unset
 * (`{{string:entityId|}}`, `{{number:min|0}}`); without one an unset property is refused.
 *
 * An object with one of these keys is replaced by its value:
 * - `$dp`: a length, or a float expression, in dp, scaled to the document's pixels.
 * - `$number`: a number property (`int` or `float`) as written, or scaled to pixels with `"unit":
 *   "dp"`; a `@state` reference for a read of number state; else `default`.
 * - `$text`: a string property, as a literal or a `@state` reference; else `default`.
 * - `$int`: an integer literal property, or a float one that holds a whole number; else `default`.
 * - `$color`: a colour property, a `#RRGGBB` or `#AARRGGBB` literal held as `string` or `color`,
 *   written as that literal; with `"as": "reference"` declared as a colour resource and written
 *   `@colors.<name>`, as a `colorTween` takes it; else `default`. A theme colour is refused.
 * - `$fraction`: a Boolean property, as `1`/`0` or a `@state` reference (a `colorTween` fraction);
 *   else `default`.
 * - `$context`: a value an enclosing recipe's slot provides, else `default`; dropped when neither.
 * - `$switch`: the `cases` entry an `enum`, `string` or `bool` (`"true"`/`"false"`) literal names;
 *   the `default` case when the property is unset, and `else` for a value no case names. A `null`
 *   case writes nothing: its key is left out, its array entry dropped.
 *
 * `states` maps a property to a state name template (`"isOn": "{{string:entityId}}.is_on"`): while
 * every property that name reads is set and not blank, `$text`, `$fraction`, `$number`,
 * `{{fraction:…}}` and `{{number:…}}` read that named state instead of the property. It is declared
 * once under that name verbatim, as a document's own state is (a domain-qualified `HA:…` name too),
 * of the property's kind (`string`, `bool`, or `float` for `int` and `float`), starting at the
 * property's literal or the reading directive's `default`; a document that declares it already
 * keeps its own. So a component that binds `<entityId>.is_on` itself, as `HaCardStatusChip(entityId
 * = …)` does, is restated without the design declaring the state.
 *
 * In an array, `{"$slot": name}` is the slot's lowered children, `{"$modifiers": "authored"}` the
 * node's own modifiers and `{"$event": name}` its `onClick`: the event's own `actions` (templates,
 * expanded like the body, for what the component itself does on a tap, such as a `hostAction`) then
 * the authored ones, when there are any. In an object, `"$spread"` merges the object its template
 * yields. Keys whose value is dropped are omitted. `declare` holds root operations each instance
 * writes before the layout, such as the `colorTween`s of `compose-preview-state-v1`.
 *
 * A host action, the recipe's or an authored one, is written as the stock parser reads it:
 * `{"type": "hostAction", "name": "ha", "value": "<text>"}` (or with no value), the operation
 * `hostAction(name.rs, value.rs)` writes. The parser sends a value as text only, so a number is
 * refused.
 */
class RemoteJsonRecipeBook(source: JsonObject) {
  class Color(val name: String, val value: String)

  /**
   * One component's lowering.
   *
   * @property properties the authored properties it reads, by kind (`string`, `enum`, `int`,
   *   `float`, `bool`, `color`); any other property is refused. A property `states` maps follows a
   *   state of its kind.
   * @property slots each slot's `axis` (`row` or `column`, for a child's `weight`), the `context`
   *   it gives its children, and `empty` when content there has no recipe evidence yet.
   * @property events the events it maps to `onClick`; `writesBack` names the property a change
   *   writes back to, as the Remote Kotlin export does, and `actions` the action templates the
   *   component's own tap runs.
   * @property states the state name template each property follows while the properties it reads
   *   are set (`"isOn": "{{string:entityId}}.is_on"`).
   */
  class Recipe(
    val componentId: String,
    val component: String,
    val properties: Map<String, String>,
    val slots: Map<String, JsonObject>,
    val events: Map<String, JsonObject>,
    val declare: List<JsonElement>,
    val body: JsonObject,
    val states: Map<String, String>,
  ) {
    constructor(
      componentId: String,
      component: String,
      properties: Map<String, String>,
      slots: Map<String, JsonObject>,
      events: Map<String, JsonObject>,
      declare: List<JsonElement>,
      body: JsonObject,
    ) : this(componentId, component, properties, slots, events, declare, body, emptyMap())
  }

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
        states =
          (recipe["states"] as? JsonObject).orEmpty().mapValues {
            requireNotNull((it.value as? JsonPrimitive)?.takeIf { p -> p.isString }?.content) {
              "recipes.$id.states.${it.key}"
            }
          },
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
