package ee.schimke.composeai.uibuilder.export

import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.REMOTE_JSON_RECIPES_FIXTURE
import kotlin.test.*
import kotlinx.serialization.json.*

/**
 * The recipe engine (`docs/design/REMOTE_JSON_RECIPES.md`), run on a copy of the book
 * remote-m3-catalog publishes. That catalog owns the recipes and proves them against its
 * components.
 */
val RemoteDocumentJsonRecipesTest by testSuite {
  test("texts take each type role's values from the native capture") {
    val texts = emitted(remoteM3CaptureCard()).find { it.type() == "text" }
    val byValue = texts.associateBy { it["value"]!!.jsonPrimitive.content }
    // value -> fontSize, fontWeight, letterSpacing, lineHeightMultiplier
    val expected =
      mapOf(
        "Living room" to listOf(18.0, 500.0, 0.011111111, 1.1111112),
        "Kitchen" to listOf(16.0, 550.0, 0.025, 1.125),
      )
    expected.forEach { (value, style) ->
      val text = byValue.getValue(value)
      assertEquals(
        style,
        listOf("fontSize", "fontWeight", "letterSpacing", "lineHeightMultiplier").map {
          text[it]!!.jsonPrimitive.double
        },
        value,
      )
      assertEquals("default", text["fontFamily"]!!.jsonPrimitive.content)
      assertEquals(
        listOf("wdth", "wght", "pnum"),
        text["fontAxis"]!!.jsonArray.map { it.jsonPrimitive.content },
      )
    }
    // Card content reads the card's content colour; a switch label its tweened one, three lines.
    assertEquals(
      "@colors.USER:WearM3.onSurfaceVariant",
      byValue.getValue("Kitchen")["color"]!!.jsonPrimitive.content,
    )
    val label = texts.single { it["fontSize"]!!.jsonPrimitive.double == 15.0 }
    assertTrue(label["color"]!!.jsonPrimitive.content.matches(Regex("@colors\\.__rc_\\d+_label")))
    assertEquals(3, label["maxLines"]!!.jsonPrimitive.int)
    assertEquals("ellipsis", label["overflow"]!!.jsonPrimitive.content)
  }

  test("density scales lengths but not type proportions") {
    val text = emitted(remoteM3CaptureCard(density = 2)).find { it.type() == "text" }.first()
    assertEquals(36.0, text["fontSize"]!!.jsonPrimitive.double)
    assertEquals(0.011111111, text["letterSpacing"]!!.jsonPrimitive.double)
  }

  test("colours are the theme's names and values") {
    val source = emitted(remoteM3CaptureCard())
    val colors = source.find { it.type() == "resources" }.single()["colors"]!!.jsonObject
    assertEquals(JsonPrimitive("#FF332E3C"), colors["USER:WearM3.surfaceContainer"])
    assertEquals(JsonPrimitive("#FF4D3D76"), colors["USER:WearM3.primaryContainer"])
    assertEquals(STATE_PROFILE, source["compilerProfile"]!!.jsonPrimitive.content)
  }

  test("a bound switch tweens its colours by the state it reads") {
    val source = emitted(remoteM3CaptureCard(bound = true))
    val tweens = source.find { it.type() == "colorTween" }
    assertEquals(6, tweens.size)
    tweens.forEach {
      assertEquals("@HA:light.kitchen.is_on", it["fraction"]!!.jsonPrimitive.content)
    }
    // The canvas reads the same state as a 0..1 float through an identifier alias.
    val alias = source.find { it.type() == "integerExpression" }.single()
    assertEquals("@HA:light.kitchen.is_on", alias["value"]!!.jsonPrimitive.content)
    val thumb = source.find { it.type() == "drawCircle" }.single()
    assertEquals(
      "lerp(11, 21, ifElse(0, 1, @${alias["name"]!!.jsonPrimitive.content}))",
      thumb["cx"]!!.jsonPrimitive.content,
    )
    // A host input is written by the host: no write back.
    assertTrue(source.find { "onClick" in it }.isEmpty())
  }

  test("a literal switch is drawn at its fixed state") {
    val on = emitted(remoteM3CaptureCard(checked = true))
    assertEquals(JsonPrimitive(1), on.find { it.type() == "colorTween" }.first()["fraction"])
    assertEquals(
      "lerp(11, 21, 1)",
      on.find { it.type() == "drawCircle" }.single()["cx"]!!.jsonPrimitive.content,
    )
    val off = emitted(remoteM3CaptureCard(checked = false))
    assertEquals(JsonPrimitive(0), off.find { it.type() == "colorTween" }.first()["fraction"])
  }

  test("a switch reading design state writes its change back") {
    val source = emitted(remoteM3SeededCard())
    val click = source.find { "onClick" in it }.single()["onClick"]!!.jsonArray.single().jsonObject
    assertEquals("valueIntegerExpressionChange", click.type())
    assertEquals("@e0.is_on", click["target"]!!.jsonPrimitive.content)
  }

  test("the seeded card lowers its collapsible layouts and weights") {
    val source = emitted(remoteM3SeededCard())
    assertEquals(1, source.find { it.type() == "collapsibleColumn" }.size)
    assertEquals(2, source.find { it.type() == "collapsibleRow" }.size)
    // Two authored weighted columns in rows, and the switch's own label column.
    assertEquals(2, source.find { "horizontalWeight" in it }.size)
    assertEquals(1, source.find { "weight" in it && it.size == 1 }.size)
    // Bound text reads its string state.
    assertEquals(
      setOf("@card.title", "@e0.name", "@e0.state", "@e1.name", "@e1.state"),
      source.find { it.type() == "text" }.map { it["value"]!!.jsonPrimitive.content }.toSet(),
    )
  }

  test("a property, style or slot without evidence is refused, not dropped") {
    val colour =
      remoteM3CaptureCard().withRemoteDocumentJsonRecipes("title") {
        it.copy(properties = JsonObject(it.properties + ("color" to JsonPrimitive("#FFFF0000"))))
      }
    assertTrue(
      refusals(colour).any { "nodes.title.properties.color" in it && "recipe" in it },
      "${refusals(colour)}",
    )
    val display =
      remoteM3CaptureCard().withRemoteDocumentJsonRecipes("title") {
        it.copy(
          properties =
            JsonObject(
              it.properties +
                ("style" to
                  buildJsonObject {
                    put("type", "enum")
                    put("value", "displayLarge")
                  }),
            ),
        )
      }
    assertTrue(refusals(display).any { "displayLarge" in it && "no evidence" in it })
    val icon =
      remoteM3CaptureCard().withRemoteDocumentJsonRecipes("switch") {
        it.copy(slots = it.slots + ("icon" to listOf("state")))
      }
    assertTrue(refusals(icon).any { "nodes.switch.slots.icon" in it })
  }

  test("a component without a recipe is still refused") {
    val slider =
      remoteM3CaptureCard().withRemoteDocumentJsonRecipes("switch") {
        it.copy(
          componentId = "remote-m3/remote-slider",
          properties = JsonObject(emptyMap()),
          slots = emptyMap(),
        )
      }
    assertTrue(
      refusals(slider).any {
        "remote-m3/remote-slider needs a declared Remote JSON lowering recipe" in it
      },
    )
  }

  test("a weight outside a row or column is refused") {
    val boxed =
      remoteM3CaptureCard()
        .withRemoteDocumentJsonRecipes("row") {
          it.copy(componentId = "layout/box", properties = JsonObject(emptyMap()))
        }
        .withRemoteDocumentJsonRecipes("switch") {
          it.copy(
            properties =
              JsonObject(
                it.properties +
                  ("weight" to
                    buildJsonObject {
                      put("type", "float")
                      put("value", 1.0)
                    }),
              ),
          )
        }
    assertTrue(
      refusals(boxed).any { "nodes.switch.properties.weight" in it && "row or column" in it },
    )
  }

  test("a weighted loop template takes the axis of the column the loop writes") {
    val weight = buildJsonObject {
      put("type", "float")
      put("value", 1.0)
    }
    val document =
      UiBuilderDocument(
        "ui-builder-design-v1",
        "loop",
        "loop",
        1,
        JsonObject(emptyMap()),
        JsonObject(emptyMap()),
        JsonObject(emptyMap()),
        listOf("root"),
        listOf(
            UiBuilderNode("root", "layout/row", slots = mapOf("children" to listOf("loop"))),
            UiBuilderNode(
              "loop",
              "layout/for-each",
              properties =
                buildJsonObject {
                  putJsonObject("data") {
                    put("type", "list")
                    putJsonArray("values") {
                      addJsonObject {
                        put("type", "object")
                        putJsonObject("fields") {}
                      }
                    }
                  }
                },
              slots = mapOf("template" to listOf("item")),
            ),
            UiBuilderNode(
              "item",
              "layout/box",
              properties = buildJsonObject { put("weight", weight) },
            ),
          )
          .associateBy { it.id },
      )
    val source = emitted(document)
    assertEquals(1, source.find { "verticalWeight" in it }.size)
    assertTrue(source.find { "horizontalWeight" in it }.isEmpty())
  }

  test("a catalog's recipes are read from its status semantics") {
    val declared = Json.parseToJsonElement(REMOTE_JSON_RECIPES_FIXTURE).jsonObject
    val book =
      RemoteJsonRecipeBook.of(
        JsonObject(mapOf(RemoteJsonRecipeBook.STATUS_SEMANTICS_KEY to declared)),
      )
    assertEquals(remoteJsonRecipesFixture.recipes.keys, book.recipes.keys)
    assertSame(RemoteJsonRecipeBook.EMPTY, RemoteJsonRecipeBook.of(JsonObject(emptyMap())))
    assertFailsWith<IllegalArgumentException> {
      RemoteJsonRecipeBook.of(
        JsonObject(mapOf(RemoteJsonRecipeBook.STATUS_SEMANTICS_KEY to JsonPrimitive("no"))),
      )
    }
  }

  test("the builder ships no recipes, so a catalog component without its catalog's is refused") {
    val reasons = refusals(remoteM3SeededCard(), RemoteJsonRecipeBook.EMPTY)
    assertTrue(reasons.any { "remote-m3/remote-card" in it }, "$reasons")
  }
}

private const val STATE_PROFILE = RemoteDocumentJsonExporter.STATE_PROFILE

private fun emitted(document: UiBuilderDocument): JsonObject {
  val result = RemoteDocumentJsonExporter.export(document, remoteJsonRecipesFixture)
  assertIs<RemoteDocumentJsonExporter.Result.Emitted>(result, "$result")
  return Json.parseToJsonElement(result.source).jsonObject
}

private fun refusals(
  document: UiBuilderDocument,
  recipes: RemoteJsonRecipeBook = remoteJsonRecipesFixture,
): List<String> {
  val result = RemoteDocumentJsonExporter.export(document, recipes)
  assertIs<RemoteDocumentJsonExporter.Result.Refused>(result, "$result")
  return result.reasons
}

private fun JsonElement.find(predicate: (JsonObject) -> Boolean): List<JsonObject> = buildList {
  fun walk(value: JsonElement) {
    when (value) {
      is JsonObject -> {
        if (predicate(value)) add(value)
        value.values.forEach(::walk)
      }
      is JsonArray -> value.forEach(::walk)
      else -> Unit
    }
  }
  walk(this@find)
}

private fun JsonObject.type() = this["type"]?.jsonPrimitive?.contentOrNull

private fun UiBuilderDocument.withRemoteDocumentJsonRecipes(
  id: String,
  change: (UiBuilderNode) -> UiBuilderNode,
) = copy(nodes = nodes + (id to change(nodes.getValue(id))))
