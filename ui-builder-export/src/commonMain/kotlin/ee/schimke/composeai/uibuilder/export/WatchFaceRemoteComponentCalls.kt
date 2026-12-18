package ee.schimke.composeai.uibuilder.export

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * How a catalog's component is written as a Kotlin call, as the catalog publishes it: the function,
 * its imports, and per parameter the property it comes from and the kind of value it is.
 *
 * The catalog owns this. An exporter interprets the small vocabulary of [Argument.value] and knows
 * no component: a library adding a component adds its call to its catalog, and the export follows
 * without a change here. `rc-watchface` (watchface-tools' `ui-builder-catalog-remote`) publishes
 * one for every `rc/…` component in its `remoteComposeSource` policy, generated from the registry
 * its interpreter plays.
 */
data class RemoteComponentCall(
  val function: String,
  val imports: List<String>,
  val arguments: List<Argument>,
) {
  /**
   * One parameter: [parameter] takes the node's [property], or [default] when the node does not set
   * it, written as [value]:
   * - `float` `12f`; `int` `12`, clamped to [min]..[max];
   * - `boolean` `true`, or with [trueWhen] whether the value is that word;
   * - `string` a string literal;
   * - `color` an ARGB literal, configuration references resolved; `optionalColor` the same, or
   *   `null` for `none`;
   * - `enum` the value upper-cased with `-` as `_`, one of [allowedValues] or else the default;
   * - `intSet` `setOf(3, 6)` from `3,6`.
   *
   * With a [template] the literal replaces its `%s`.
   */
  data class Argument(
    val parameter: String,
    val property: String,
    val value: String,
    val default: String? = null,
    val template: String? = null,
    val min: Int? = null,
    val max: Int? = null,
    val trueWhen: String? = null,
    val allowedValues: List<String> = emptyList(),
  )

  companion object {
    /** The value kinds this build writes; a call using another is not offered. */
    val VALUE_KINDS: Set<String> =
      setOf("float", "int", "boolean", "string", "color", "optionalColor", "enum", "intSet")

    /**
     * The calls a catalog publishes, by component id: its `remoteComposeSource` policy's `calls`
     * ([WatchFaceRemoteComposeSourceFormat]). A call that is malformed, or uses a value kind this
     * build does not write, is left out, so its component is exported as a note rather than as
     * wrong source.
     */
    fun from(policy: JsonObject): Map<String, RemoteComponentCall> {
      val calls = policy["calls"] as? JsonObject ?: return emptyMap()
      return calls.entries
        .mapNotNull { (id, call) -> (call as? JsonObject)?.let(::parse)?.let { id to it } }
        .toMap()
    }

    private fun parse(call: JsonObject): RemoteComponentCall? {
      val function = call.text("function")?.takeIf { IDENTIFIER.matches(it) } ?: return null
      val arguments =
        (call["arguments"] as? JsonArray ?: return null).map { element ->
          val a = element as? JsonObject ?: return null
          val parameter = a.text("parameter")?.takeIf { IDENTIFIER.matches(it) } ?: return null
          val property = a.text("property") ?: return null
          val value = a.text("value")?.takeIf { it in VALUE_KINDS } ?: return null
          // A template that is supplied but unwritable rejects the call: writing the bare value
          // would type-check against nothing the parameter takes.
          val template =
            if ("template" in a) a.text("template")?.takeIf { TEMPLATE.matches(it) } ?: return null
            else null
          Argument(
            parameter = parameter,
            property = property,
            value = value,
            default = a.text("default"),
            template = template,
            min = (a["min"] as? JsonPrimitive)?.intOrNull,
            max = (a["max"] as? JsonPrimitive)?.intOrNull,
            trueWhen = a.text("trueWhen"),
            allowedValues =
              (a["allowedValues"] as? JsonArray).orEmpty().mapNotNull {
                (it as? JsonPrimitive)?.contentOrNull
              },
          )
        }
      val imports =
        (call["imports"] as? JsonArray).orEmpty().map {
          (it as? JsonPrimitive)?.contentOrNull?.takeIf { name -> QUALIFIED.matches(name) }
            ?: return null
        }
      return RemoteComponentCall(function, imports, arguments)
    }

    private fun JsonObject.text(name: String): String? =
      (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

    // What the catalog writes lands in generated source: names must be names.
    private val IDENTIFIER = Regex("[A-Za-z_][A-Za-z0-9_]*")
    private val QUALIFIED = Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")
    // `Name.%s` or `Name.call(%s)`: one value slot, and nothing else that is not a name.
    private val TEMPLATE =
      Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*(\\.%s|\\(%s\\))")
  }
}
