package ee.schimke.composeai.uibuilder.export

import kotlin.test.*
import kotlinx.serialization.json.*

/**
 * The directives a catalog of Kotlin `String`, `Float`, `Boolean` and `RemoteColor` parameters
 * needs (`ha-cards`), run on [haCardsRecipeBook]. Each assertion is the exact JSON written.
 */
class RemoteJsonRecipeDirectivesTest {
  private fun emitted(
    document: UiBuilderDocument,
    book: RemoteJsonRecipeBook = haCardsRecipeBook,
  ): RemoteDocumentJsonExporter.Result.Emitted {
    val result = RemoteDocumentJsonExporter.export(document, book)
    assertIs<RemoteDocumentJsonExporter.Result.Emitted>(result, "$result")
    return result
  }

  private fun root(document: UiBuilderDocument): JsonArray =
    Json.parseToJsonElement(emitted(document).source).jsonObject["root"]!!.jsonArray

  private fun refusals(
    document: UiBuilderDocument,
    book: RemoteJsonRecipeBook = haCardsRecipeBook,
  ) =
    assertIs<RemoteDocumentJsonExporter.Result.Refused>(
        RemoteDocumentJsonExporter.export(document, book),
      )
      .reasons

  private fun json(text: String) = Json.parseToJsonElement(text)

  private fun text(vararg properties: Pair<String, JsonObject>, density: Int = 1) =
    haCardsDocument(
      haNode("ha-cards/remote-text", "text" to haLiteral("string", "Sonos"), *properties),
      density,
    )

  @Test
  fun `a number, a string choice, a colour and a whole float are read from properties`() {
    assertEquals(
      json(
        """{"type":"text","value":"Sonos","fontSize":36.0,"fontWeight":700,
            "color":"#FF8B9099","maxLines":1,"modifiers":[]}""",
      ),
      root(
        text(
          "fontSize" to haLiteral("float", 18.0),
          "fontWeight" to haLiteral("string", "bold"),
          "color" to haLiteral("string", "#FF8B9099"),
          "maxLines" to haLiteral("float", 1.0),
          density = 2,
        ),
      )[1],
    )
  }

  @Test
  fun `unset properties take each directive's default`() {
    assertEquals(
      json(
        """{"type":"text","value":"Sonos","fontSize":24.0,"fontWeight":400,
            "color":"#FFFFFFFF","modifiers":[]}""",
      ),
      root(text(density = 2))[1],
    )
  }

  @Test
  fun `a number without a unit is written as authored`() {
    val book =
      RemoteJsonRecipeBook.parse(
        $$"""{"schema":"compose-ui-builder-remote-json-recipes/v1","recipes":{"x/n":{
          "properties":{"n":"float"},
          "body":{"type":"box","alpha":{"$number":"n"},"other":{"$number":"m","default":3}}}}}""",
      )
    val document = haCardsDocument(haNode("x/n", "n" to haLiteral("float", 0.5)), density = 2)
    val source = Json.parseToJsonElement(emitted(document, book).source).jsonObject
    assertEquals(json("""{"type":"box","alpha":0.5,"other":3}"""), source["root"]!!.jsonArray[1])
  }

  @Test
  fun `values the format cannot read are refused with their paths`() {
    assertEquals(
      listOf("nodes.remote-text.properties.maxLines: expected an integer literal"),
      refusals(text("maxLines" to haLiteral("float", 1.5))),
    )
    assertEquals(
      listOf(
        "nodes.remote-text.properties.fontWeight: the ha-cards/remote-text recipe has no " +
          "evidence for 'black' (it has normal, medium, bold)",
      ),
      refusals(text("fontWeight" to haLiteral("string", "black"))),
    )
    assertEquals(
      listOf(
        "nodes.remote-text.properties.color: expected a #RRGGBB or #AARRGGBB literal; resolve a " +
          "theme colour or a binding before JSON export",
      ),
      refusals(text("color" to haLiteral("string", "primary"))),
    )
    assertEquals(
      listOf(
        "nodes.remote-text.properties.color: expected a #RRGGBB or #AARRGGBB literal; resolve a " +
          "theme colour or a binding before JSON export",
      ),
      refusals(
        text(
          "color" to
            buildJsonObject {
              put("type", "token")
              put("value", "md.sys.color.primary")
            },
        ),
      ),
    )
    assertEquals(
      listOf(
        "nodes.remote-text.properties.fontSize: expected a number literal or a number state read",
      ),
      refusals(text("fontSize" to haLiteral("string", "18"))),
    )
    assertEquals(
      listOf(
        "nodes.remote-text.properties.fontWeight: expected an enum, string or Boolean literal",
      ),
      refusals(text("fontWeight" to haLiteral("int", 700))),
    )
  }

  private fun chip(
    vararg properties: Pair<String, JsonObject>,
    stateVariables: JsonObject = JsonObject(emptyMap()),
  ) =
    haCardsDocument(
      haNode("ha-cards/status-chip", "status" to haLiteral("string", "Playing"), *properties),
      stateVariables = stateVariables,
    )

  @Test
  fun `an entity id binds the states the component binds, declared verbatim`() {
    val result =
      emitted(
        chip(
          "isOn" to haLiteral("bool", true),
          "entityId" to haLiteral("string", "media_player.kitchen"),
          "activeColor" to haLiteral("string", "#FF34D17A"),
          "inactiveColor" to haLiteral("string", "#FF6B7078"),
        ),
      )
    val root = Json.parseToJsonElement(result.source).jsonObject["root"]!!.jsonArray
    assertEquals(
      json(
        """{"type":"resources",
            "colors":{"__rc_0_inactiveColor":"#FF6B7078","__rc_0_activeColor":"#FF34D17A"},
            "integers":{"media_player.kitchen.is_on":{"value":1,"export":true}},
            "variables":{}}""",
      ),
      root[0],
    )
    assertEquals(
      json("""{"type":"mutableString","name":"media_player.kitchen.state","value":"Playing"}"""),
      root[1],
    )
    assertEquals(
      json(
        """{"type":"colorTween","name":"__rc_0_accent","from":"@colors.__rc_0_inactiveColor",
            "to":"@colors.__rc_0_activeColor","fraction":"@media_player.kitchen.is_on"}""",
      ),
      root[2],
    )
    assertEquals(
      JsonPrimitive("@media_player.kitchen.state"),
      root[3].jsonObject["children"]!!.jsonArray[1].jsonObject["value"],
    )
    // The host bridge learns the kinds, as for the document's own state.
    assertEquals(
      mapOf("media_player.kitchen.is_on" to "bool", "media_player.kitchen.state" to "string"),
      result.stateKinds,
    )
  }

  @Test
  fun `a domain-qualified entity is declared under its full name`() {
    val result = emitted(chip("entityId" to haLiteral("string", "HA:light.kitchen")))
    assertEquals(
      mapOf("HA:light.kitchen.is_on" to "bool", "HA:light.kitchen.state" to "string"),
      result.stateKinds,
    )
    // isOn is unset: the state starts at the directive's default, off.
    assertContains(result.source, """"HA:light.kitchen.is_on":{"value":0,"export":true}""")
  }

  @Test
  fun `without an entity id the properties are read, an unset Boolean at its default`() {
    val root = root(chip("entityId" to haLiteral("string", " ")))
    assertEquals(
      json(
        """{"type":"colorTween","name":"__rc_0_accent","from":"@colors.__rc_ha_inactive",
            "to":"@colors.__rc_ha_active","fraction":0}""",
      ),
      root[1],
    )
    assertEquals(
      JsonPrimitive("Playing"),
      root[2].jsonObject["children"]!!.jsonArray[1].jsonObject["value"],
    )
  }

  @Test
  fun `a state the document declares keeps its own declaration`() {
    val declared = buildJsonObject {
      putJsonObject("media_player.kitchen.is_on") {
        put("valueType", "bool")
        put("initialValue", false)
        put("persistence", "host")
      }
    }
    val source =
      emitted(
          chip(
            "isOn" to haLiteral("bool", true),
            "entityId" to haLiteral("string", "media_player.kitchen"),
            stateVariables = declared,
          ),
        )
        .source
    assertContains(source, """"media_player.kitchen.is_on":{"value":0,"export":true}""")
  }

  @Test
  fun `a bound state name that cannot be declared is refused`() {
    val declared = buildJsonObject {
      putJsonObject("media_player.kitchen.state") {
        put("valueType", "int")
        put("initialValue", 1)
      }
    }
    assertEquals(
      listOf(
        "nodes.status-chip.properties.status: media_player.kitchen.state is int state, not string",
      ),
      refusals(
        chip("entityId" to haLiteral("string", "media_player.kitchen"), stateVariables = declared),
      ),
    )
    assertTrue(
      refusals(chip("entityId" to haLiteral("string", "not an entity")))
        .contains(
          "nodes.status-chip.recipe.states.isOn: 'not an entity.is_on' is not a state name",
        ),
    )
  }

  @Test
  fun `a bar meter reads its numbers into an expression, or the entity's numeric state`() {
    val bar = haFixture("bar-meter", 0)
    val fill = root(bar)[1].jsonObject["children"]!!.jsonArray[0].jsonObject["modifiers"]!!
    assertEquals(
      json(
        """[{"width":"(120 * (@input_number.kitchen_speaker_volume.numeric_state - 0.0) / (100.0 - 0.0)) * 2.0"},
            {"height":16.0},{"background":"#FF38BDF8"}]""",
      ),
      fill,
    )
    assertContains(
      emitted(bar).source,
      """"variables":{"input_number.kitchen_speaker_volume.numeric_state":{"value":40.0,"export":true}}""",
    )
    val literal = haFixture("bar-meter", 1)
    assertEquals(
      json("""{"width":"120 * (40.0 - 0.0) / (100.0 - 0.0)"}"""),
      root(literal)[1].jsonObject["children"]!!.jsonArray[0].jsonObject["modifiers"]!!.jsonArray[0],
    )
  }

  private fun haFixture(component: String, index: Int) =
    haCardsFixtures().filter { it.id == component }[index]

  private fun JsonArray.column() = last().jsonObject

  @Test
  fun `a button's tap is the component's host action, chosen from its properties`() {
    val named = root(haFixture("button", 0)).column()
    assertEquals(
      json(
        """[{"onClick":[{"type":"hostAction","name":"ha.entity_action",
            "value":"{\"entityId\":\"input_boolean.kitchen_speaker_playing\",\"action\":\"toggle\"}"}]}]""",
      ),
      named["modifiers"],
    )
    val toggle = root(haFixture("button", 1)).column()
    assertEquals(
      json(
        """[{"onClick":[{"type":"hostAction","name":"ha",
            "value":"{\"type\":\"ee.schimke.ha.rc.components.HaAction.Toggle\",\"entityId\":\"media_player.kitchen\"}"}]}]""",
      ),
      toggle["modifiers"],
    )
    // No entity, no action.
    assertEquals(JsonArray(emptyList()), root(haFixture("button", 2)).column()["modifiers"])
  }

  @Test
  fun `a Boolean switch chooses the children, and a null case writes nothing`() {
    fun children(index: Int) =
      root(haFixture("button", index)).column()["children"]!!.jsonArray.map {
        it.jsonObject["type"]!!.jsonPrimitive.content
      }
    assertEquals(listOf("box", "text"), children(0)) // showName = true
    assertEquals(listOf("box"), children(1)) // showName = false
    assertEquals(listOf("box", "text"), children(2)) // unset: the default case, true
  }

  @Test
  fun `the component's own actions run before the authored ones`() {
    val document =
      haCardsDocument(
        haNode(
          "ha-cards/button",
          "name" to haLiteral("string", "Play"),
          "entityId" to haLiteral("string", "media_player.kitchen"),
          eventBindings =
            buildJsonObject {
              put("click", json("""[{"type":"hostAction","name":"log","value":"tap"}]"""))
            },
        ),
      )
    assertEquals(
      json(
        """[{"onClick":[
            {"type":"hostAction","name":"ha",
             "value":"{\"type\":\"ee.schimke.ha.rc.components.HaAction.MoreInfo\",\"entityId\":\"media_player.kitchen\"}"},
            {"type":"hostAction","name":"log","value":"tap"}]}]""",
      ),
      root(document).column()["modifiers"],
    )
  }

  @Test
  fun `string placeholders are escaped for JSON, and an unset one needs a default`() {
    val book =
      RemoteJsonRecipeBook.parse(
        $$"""{"schema":"compose-ui-builder-remote-json-recipes/v1","recipes":{"x/s":{
          "properties":{"s":"string"},
          "body":{"type":"text","value":"{{json:s}}|{{string:s}}|{{string:t|none}}"}}}}""",
      )
    val document = haCardsDocument(haNode("x/s", "s" to haLiteral("string", "a\"b")))
    assertEquals(
      JsonPrimitive("a\\\"b|a\"b|none"),
      Json.parseToJsonElement(emitted(document, book).source)
        .jsonObject["root"]!!
        .jsonArray[1]
        .jsonObject["value"],
    )
    val strict =
      RemoteJsonRecipeBook.parse(
        $$"""{"schema":"compose-ui-builder-remote-json-recipes/v1","recipes":{"x/s":{
          "properties":{"s":"string"},"body":{"type":"text","value":"{{string:s}}"}}}}""",
      )
    assertEquals(
      listOf("nodes.s.properties.s: expected a string literal"),
      refusals(haCardsDocument(haNode("x/s")), strict),
    )
  }

  @Test
  fun `a state template must be text`() {
    assertFailsWith<IllegalArgumentException> {
      RemoteJsonRecipeBook.parse(
        """{"schema":"compose-ui-builder-remote-json-recipes/v1","recipes":{"x/s":{
          "states":{"s":1},"body":{"type":"box"}}}}""",
      )
    }
  }

  @Test
  fun `a bound number with an unset property reads the state, not the fallback`() {
    val bar = haFixture("bar-meter", 2)
    val source = emitted(bar).source
    assertContains(
      source,
      """"variables":{"input_number.kitchen_speaker_volume.numeric_state":{"value":0.0,"export":true}}""",
    )
    assertEquals(
      json(
        """{"width":"120 * (@input_number.kitchen_speaker_volume.numeric_state - 0) / (100 - 0)"}""",
      ),
      root(bar)[1].jsonObject["children"]!!.jsonArray[0].jsonObject["modifiers"]!!.jsonArray[0],
    )
  }

  @Test
  fun `a domain-qualified number state is read in an expression through an alias`() {
    val bar = root(haFixture("bar-meter", 3))
    assertEquals(
      json(
        """{"type":"variable","vtype":"float","name":"__rc_1","value":"@HA:input_number.volume.numeric_state"}""",
      ),
      bar[1],
    )
    assertEquals(
      json("""{"width":"(120 * (@__rc_1 - 0) / (100 - 0)) * 2.0"}"""),
      bar[2].jsonObject["children"]!!.jsonArray[0].jsonObject["modifiers"]!!.jsonArray[0],
    )
    // `$number` in dp on the document's own qualified state is scaled through the same alias.
    val text = root(haCardsFixtures().filter { it.id == "remote-text" }[2])
    assertEquals(
      json(
        """{"type":"variable","vtype":"float","name":"__rc_1","value":"@HA:sun.sun.elevation"}""",
      ),
      text[1],
    )
    assertEquals(JsonPrimitive("(@__rc_1) * 2.0"), text[2].jsonObject["fontSize"])
  }

  /** A card that draws a whole card as itself and a surface, which turns its children's off. */
  private val cards =
    RemoteJsonRecipeBook.parse(
      $$"""{"schema":"compose-ui-builder-remote-json-recipes/v1","recipes":{
        "x/card":{"unwrap":{"slot":"content","components":["x/tile"]},
          "slots":{"content":{"context":{"chrome":"false"}}},
          "body":{"type":"box","modifiers":[{"$modifiers":"authored"},{"padding":12}],
            "children":[{"$slot":"content"}]}},
        "x/tile":{"properties":{"name":"string"},
          "body":{"type":"text","value":"{{string:name|}}","modifiers":[
            {"$switch":"chrome","source":"context","default":"true",
             "cases":{"true":[{"background":"#FF000000"},{"padding":1}],"false":null}}]}},
        "x/label":{"properties":{"name":"string"},
          "body":{"type":"text","value":"{{string:name|}}"}}}}""",
    )

  private fun nested(parent: UiBuilderNode, vararg children: UiBuilderNode) =
    UiBuilderDocument(
      "ui-builder-design-v1",
      parent.id,
      parent.id,
      1,
      buildJsonObject { put("systemId", "ha-cards") },
      buildJsonObject {
        put("widthDp", 320)
        put("heightDp", 160)
        put("density", 1)
      },
      JsonObject(emptyMap()),
      listOf(parent.id),
      (listOf(parent) + children).associateBy { it.id },
    )

  private fun card(vararg children: UiBuilderNode, modifiers: JsonArray = JsonArray(emptyList())) =
    nested(
      UiBuilderNode(
        "card",
        "x/card",
        modifiers = modifiers,
        slots = mapOf("content" to children.map { it.id }),
      ),
      *children,
    )

  private fun child(id: String, component: String) =
    UiBuilderNode(
      id,
      component,
      properties = buildJsonObject { put("name", haLiteral("string", id)) },
    )

  @Test
  fun `a card holding one whole card is that card, which keeps its own chrome`() {
    assertEquals(
      json(
        """{"type":"text","value":"a","modifiers":[{"background":"#FF000000"},{"padding":1}]}""",
      ),
      Json.parseToJsonElement(emitted(card(child("a", "x/tile")), cards).source)
        .jsonObject["root"]!!
        .jsonArray[1],
    )
  }

  @Test
  fun `anything else sits in the card, whose context turns a tile's chrome off`() {
    assertEquals(
      json(
        """{"type":"box","modifiers":[{"padding":12}],"children":[
            {"type":"text","value":"a","modifiers":[]},
            {"type":"text","value":"b","modifiers":[]}]}""",
      ),
      Json.parseToJsonElement(
          emitted(card(child("a", "x/tile"), child("b", "x/tile")), cards).source,
        )
        .jsonObject["root"]!!
        .jsonArray[1],
    )
    assertEquals(
      json(
        """{"type":"box","modifiers":[{"padding":12}],"children":[{"type":"text","value":"c"}]}""",
      ),
      Json.parseToJsonElement(emitted(card(child("c", "x/label")), cards).source)
        .jsonObject["root"]!!
        .jsonArray[1],
    )
  }

  @Test
  fun `a card with content in another slot is not unwrapped, and that content is refused`() {
    val tile = child("a", "x/tile")
    val label = child("c", "x/label")
    val document =
      nested(
        UiBuilderNode(
          "card",
          "x/card",
          slots = mapOf("content" to listOf(tile.id), "footer" to listOf(label.id)),
        ),
        tile,
        label,
      )
    assertEquals(
      listOf("nodes.card.slots.footer: the x/card recipe has no lowering for content here"),
      RemoteDocumentJsonExporter.export(document, cards)
        .let { assertIs<RemoteDocumentJsonExporter.Result.Refused>(it, "$it") }
        .reasons,
    )
  }

  @Test
  fun `an unwrapped card's own modifiers come before the whole card's`() {
    val modifiers =
      json("""[{"type":"padding","startDp":4,"topDp":4,"endDp":4,"bottomDp":4}]""").jsonArray
    val root =
      Json.parseToJsonElement(
          emitted(card(child("a", "x/tile"), modifiers = modifiers), cards).source,
        )
        .jsonObject["root"]!!
        .jsonArray[1]
        .jsonObject
    assertEquals(3, root["modifiers"]!!.jsonArray.size, "$root")
    assertEquals(json("""{"background":"#FF000000"}"""), root["modifiers"]!!.jsonArray[1])
  }

  @Test
  fun `a reading drops a whole number's fraction and a seeded state starts at its template`() {
    // `text` is no property: a seeded state needs none.
    val book =
      RemoteJsonRecipeBook.parse(
        $$"""{"schema":"compose-ui-builder-remote-json-recipes/v1","recipes":{"x/m":{
          "properties":{"value":"float","unit":"string","entityId":"string"},
          "states":{"text":{"name":"{{string:entityId}}.state",
                            "initial":"{{reading:value}} {{string:unit|}}"}},
          "body":{"type":"text","value":{"$text":"text","default":"{{reading:value}}"}}}}}""",
      )
    fun source(value: Double, vararg more: Pair<String, JsonObject>) =
      emitted(haCardsDocument(haNode("x/m", "value" to haLiteral("float", value), *more)), book)
        .source
    assertContains(source(46.0), """"value":"46"""")
    assertContains(source(21.5), """"value":"21.5"""")
    val bound =
      source(
        21.0,
        "unit" to haLiteral("string", "°C"),
        "entityId" to haLiteral("string", "sensor.t"),
      )
    assertContains(bound, """{"type":"mutableString","name":"sensor.t.state","value":"21 °C"}""")
    assertContains(bound, """"value":"@sensor.t.state"""")
  }

  @Test
  fun `a seeded state that reads itself is refused, not expanded forever`() {
    val book =
      RemoteJsonRecipeBook.parse(
        $$"""{"schema":"compose-ui-builder-remote-json-recipes/v1","recipes":{"x/s":{
          "properties":{"value":"float","entityId":"string"},
          "states":{"value":{"name":"{{string:entityId}}.state","initial":"{{number:value}}"}},
          "body":{"type":"text","value":{"$text":"value"}}}}}""",
      )
    val reasons =
      refusals(
        haCardsDocument(
          haNode(
            "x/s",
            "value" to haLiteral("float", 4.0),
            "entityId" to haLiteral("string", "sensor.t"),
          ),
        ),
        book,
      )
    assertTrue(reasons.any { "reads the state itself" in it }, "$reasons")
  }

  @Test
  fun `a dp placeholder is a length at the document's density`() {
    val book =
      RemoteJsonRecipeBook.parse(
        $$"""{"schema":"compose-ui-builder-remote-json-recipes/v1","recipes":{"x/d":{
          "body":{"type":"box","r":"componentWidth() - {{dp:12}} - {{dp:0.5}} * {{dp:-1}}"}}}}""",
      )
    assertEquals(
      JsonPrimitive("componentWidth() - 24.0 - 1.0 * -2.0"),
      Json.parseToJsonElement(emitted(haCardsDocument(haNode("x/d"), density = 2), book).source)
        .jsonObject["root"]!!
        .jsonArray[1]
        .jsonObject["r"],
    )
  }
}
