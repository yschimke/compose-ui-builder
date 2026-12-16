package ee.schimke.composeai.uibuilder.export

import kotlinx.serialization.json.*

/**
 * A small book shaped like the one `ha-cards` (yschimke/homeassistant-remotecompose) publishes,
 * written for the engine's tests: it uses every directive a catalog of Kotlin `String`/`Float`/
 * `RemoteColor` parameters needs. The values are the components' defaults; the host-action payloads
 * are `HaAction`'s JSON. The catalog owns and proves its real recipes.
 */
internal val haCardsRecipeBook: RemoteJsonRecipeBook by lazy {
  RemoteJsonRecipeBook.parse(
    $$"""
    {
      "schema": "compose-ui-builder-remote-json-recipes/v1",
      "colors": {
        "haActive": {"name": "__rc_ha_active", "value": "#FFFFC107"},
        "haInactive": {"name": "__rc_ha_inactive", "value": "#FF8F8F8F"}
      },
      "recipes": {
        "ha-cards/remote-text": {
          "properties": {
            "text": "string", "fontSize": "float", "fontWeight": "string", "color": "color",
            "maxLines": "int"
          },
          "body": {
            "type": "text",
            "value": {"$text": "text"},
            "fontSize": {"$number": "fontSize", "unit": "dp", "default": {"$dp": 12}},
            "fontWeight": {
              "$switch": "fontWeight",
              "cases": {"normal": 400, "medium": 500, "bold": 700},
              "default": "normal"
            },
            "color": {"$color": "color", "default": "#FFFFFFFF"},
            "maxLines": {"$int": "maxLines"},
            "modifiers": [{"$modifiers": "authored"}]
          }
        },
        "ha-cards/status-chip": {
          "properties": {
            "status": "string", "isOn": "bool", "entityId": "string", "activeColor": "color",
            "inactiveColor": "color"
          },
          "states": {"isOn": "{{string:entityId}}.is_on", "status": "{{string:entityId}}.state"},
          "declare": [
            {
              "type": "colorTween",
              "name": "{{local:accent}}",
              "from": {
                "$color": "inactiveColor", "as": "reference",
                "default": "@colors.{{color:haInactive}}"
              },
              "to": {
                "$color": "activeColor", "as": "reference", "default": "@colors.{{color:haActive}}"
              },
              "fraction": {"$fraction": "isOn", "default": 0}
            }
          ],
          "body": {
            "type": "row",
            "horizontalAlignment": "start",
            "verticalAlignment": "center",
            "modifiers": [
              {"$modifiers": "authored"},
              {"padding": {"start": {"$dp": 8}, "top": {"$dp": 4}, "end": {"$dp": 8}, "bottom": {"$dp": 4}}}
            ],
            "children": [
              {
                "type": "box", "horizontalAlignment": "start", "verticalAlignment": "top",
                "modifiers": [
                  {"width": {"$dp": 8}}, {"height": {"$dp": 8}},
                  {"background": "@colors.{{local:accent}}"}
                ]
              },
              {
                "type": "text", "value": {"$text": "status"}, "fontSize": {"$dp": 12},
                "fontWeight": 400, "color": "@colors.{{local:accent}}"
              }
            ]
          }
        },
        "ha-cards/bar-meter": {
          "properties": {
            "value": "float", "min": "float", "max": "float", "color": "color", "entityId": "string"
          },
          "states": {"value": "{{string:entityId}}.numeric_state"},
          "body": {
            "type": "box", "horizontalAlignment": "start", "verticalAlignment": "top",
            "modifiers": [
              {"$modifiers": "authored"}, {"width": {"$dp": 120}}, {"height": {"$dp": 8}},
              {"background": "#33FFFFFF"}
            ],
            "children": [
              {
                "type": "box", "horizontalAlignment": "start", "verticalAlignment": "top",
                "modifiers": [
                  {"width": {"$dp": "120 * ({{number:value|0}} - {{number:min|0}}) / ({{number:max|100}} - {{number:min|0}})"}},
                  {"height": {"$dp": 8}},
                  {"background": {"$color": "color", "default": "#FFFFC107"}}
                ]
              }
            ]
          }
        },
        "ha-cards/button": {
          "properties": {
            "name": "string", "entityId": "string", "icon": "string", "showName": "bool",
            "toggleable": "bool", "isOn": "bool", "activeColor": "color", "inactiveColor": "color",
            "action": "string"
          },
          "states": {"isOn": "{{string:entityId}}.is_on"},
          "events": {
            "click": {
              "actions": [
                {
                  "$switch": "entityId", "cases": {"": null}, "default": "",
                  "else": {
                    "$switch": "action", "default": "",
                    "cases": {
                      "": {
                        "$switch": "toggleable", "default": "false",
                        "cases": {
                          "true": {
                            "type": "hostAction", "name": "ha",
                            "value": "{\"type\":\"ee.schimke.ha.rc.components.HaAction.Toggle\",\"entityId\":\"{{json:entityId}}\"}"
                          },
                          "false": {
                            "type": "hostAction", "name": "ha",
                            "value": "{\"type\":\"ee.schimke.ha.rc.components.HaAction.MoreInfo\",\"entityId\":\"{{json:entityId}}\"}"
                          }
                        }
                      }
                    },
                    "else": {
                      "type": "hostAction", "name": "ha.entity_action",
                      "value": "{\"entityId\":\"{{json:entityId}}\",\"action\":\"{{json:action}}\"}"
                    }
                  }
                }
              ]
            }
          },
          "declare": [
            {
              "type": "colorTween",
              "name": "{{local:accent}}",
              "from": {
                "$color": "inactiveColor", "as": "reference",
                "default": "@colors.{{color:haInactive}}"
              },
              "to": {
                "$color": "activeColor", "as": "reference", "default": "@colors.{{color:haActive}}"
              },
              "fraction": {"$fraction": "isOn", "default": 0}
            }
          ],
          "body": {
            "type": "column", "horizontalAlignment": "center", "verticalAlignment": "top",
            "modifiers": [{"$modifiers": "authored"}, {"$event": "click"}],
            "children": [
              {
                "$switch": "icon", "default": "light",
                "cases": {
                  "light": {
                    "type": "box", "horizontalAlignment": "start", "verticalAlignment": "top",
                    "modifiers": [
                      {"width": {"$dp": 24}}, {"height": {"$dp": 24}},
                      {"background": "@colors.{{local:accent}}"}
                    ]
                  },
                  "media": {
                    "type": "box", "horizontalAlignment": "start", "verticalAlignment": "top",
                    "modifiers": [
                      {"width": {"$dp": 24}}, {"height": {"$dp": 16}},
                      {"background": "@colors.{{local:accent}}"}
                    ]
                  }
                }
              },
              {
                "$switch": "showName", "default": "true",
                "cases": {
                  "true": {
                    "type": "text", "value": {"$text": "name"}, "fontSize": {"$dp": 14},
                    "fontWeight": 500, "color": "#FFFFFFFF"
                  },
                  "false": null
                }
              }
            ]
          }
        }
      }
    }
    """,
  )
}

internal fun haLiteral(type: String, value: Any): JsonObject = buildJsonObject {
  put("type", type)
  when (value) {
    is String -> put("value", value)
    is Boolean -> put("value", value)
    is Int -> put("value", value)
    is Double -> put("value", value)
    else -> error("unsupported literal $value")
  }
}

/** One ha-cards node at the root of a design, with the property shapes real designs hold. */
internal fun haCardsDocument(
  node: UiBuilderNode,
  density: Int = 1,
  stateVariables: JsonObject = JsonObject(emptyMap()),
) =
  UiBuilderDocument(
    "ui-builder-design-v1",
    node.id,
    node.id,
    1,
    buildJsonObject { put("systemId", "ha-cards") },
    buildJsonObject {
      put("widthDp", 320)
      put("heightDp", 160)
      put("density", density)
    },
    stateVariables,
    listOf(node.id),
    mapOf(node.id to node),
  )

internal fun haNode(
  componentId: String,
  vararg properties: Pair<String, JsonObject>,
  eventBindings: JsonObject = JsonObject(emptyMap()),
) =
  UiBuilderNode(
    componentId.substringAfter('/'),
    componentId,
    properties = JsonObject(properties.toMap()),
    eventBindings = eventBindings,
  )

/** A fixture of each recipe and the variants the tests compile. */
internal fun haCardsFixtures(): List<UiBuilderDocument> =
  listOf(
    haCardsDocument(
      haNode(
        "ha-cards/remote-text",
        "text" to haLiteral("string", "Sonos Era 100"),
        "fontSize" to haLiteral("float", 18.0),
        "fontWeight" to haLiteral("string", "bold"),
        "color" to haLiteral("string", "#FF8B9099"),
        "maxLines" to haLiteral("float", 1.0),
      ),
      density = 2,
    ),
    haCardsDocument(haNode("ha-cards/remote-text", "text" to haLiteral("string", "Defaults"))),
    haCardsDocument(
      haNode(
        "ha-cards/status-chip",
        "status" to haLiteral("string", "Playing"),
        "isOn" to haLiteral("bool", true),
        "entityId" to haLiteral("string", "media_player.kitchen"),
        "activeColor" to haLiteral("string", "#FF34D17A"),
        "inactiveColor" to haLiteral("string", "#FF6B7078"),
      ),
    ),
    haCardsDocument(haNode("ha-cards/status-chip", "status" to haLiteral("string", "Off"))),
    haCardsDocument(
      haNode(
        "ha-cards/bar-meter",
        "value" to haLiteral("float", 40.0),
        "min" to haLiteral("float", 0.0),
        "max" to haLiteral("float", 100.0),
        "color" to haLiteral("string", "#FF38BDF8"),
        "entityId" to haLiteral("string", "input_number.kitchen_speaker_volume"),
      ),
      density = 2,
    ),
    haCardsDocument(
      haNode(
        "ha-cards/bar-meter",
        "value" to haLiteral("float", 40.0),
        "min" to haLiteral("float", 0.0),
        "max" to haLiteral("float", 100.0),
      ),
    ),
    // An entity bound to an unset value: the meter reads the state, which starts at 0.
    haCardsDocument(
      haNode(
        "ha-cards/bar-meter",
        "entityId" to haLiteral("string", "input_number.kitchen_speaker_volume"),
      ),
    ),
    // A domain-qualified entity, read in an expression through a parser-safe alias.
    haCardsDocument(
      haNode(
        "ha-cards/bar-meter",
        "value" to haLiteral("float", 40.0),
        "entityId" to haLiteral("string", "HA:input_number.volume"),
      ),
      density = 2,
    ),
    haCardsDocument(
      haNode(
        "ha-cards/remote-text",
        "text" to haLiteral("string", "Elevation"),
        "fontSize" to
          buildJsonObject {
            put("type", "state")
            put("variable", "HA:sun.sun.elevation")
          },
      ),
      density = 2,
      stateVariables =
        buildJsonObject {
          putJsonObject("HA:sun.sun.elevation") {
            put("valueType", "float")
            put("initialValue", 12.0)
            put("persistence", "host")
          }
        },
    ),
    haCardsDocument(
      haNode(
        "ha-cards/button",
        "name" to haLiteral("string", "Play"),
        "entityId" to haLiteral("string", "input_boolean.kitchen_speaker_playing"),
        "icon" to haLiteral("string", "media"),
        "showName" to haLiteral("bool", true),
        "toggleable" to haLiteral("bool", true),
        "isOn" to haLiteral("bool", true),
        "activeColor" to haLiteral("string", "#FF38BDF8"),
        "inactiveColor" to haLiteral("string", "#FF2A2D32"),
        "action" to haLiteral("string", "toggle"),
      ),
    ),
    haCardsDocument(
      haNode(
        "ha-cards/button",
        "name" to haLiteral("string", "Volume"),
        "entityId" to haLiteral("string", "media_player.kitchen"),
        "showName" to haLiteral("bool", false),
        "toggleable" to haLiteral("bool", true),
      ),
    ),
    haCardsDocument(haNode("ha-cards/button", "name" to haLiteral("string", "Static"))),
  )
