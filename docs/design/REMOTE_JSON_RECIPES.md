# Remote JSON recipes

The JSON export lane (`RemoteDocumentJsonExporter` → `remotecompose-json` → `.rc`) runs on a plain
JVM. A catalog component's library usually cannot run there: `remote-material3`, for one, is
Android-only. A catalog component therefore reaches that lane only through a **recipe**, which is
authoring JSON restating what the real component writes. The compile lane (`RemoteContentEmitter`)
still calls the real components; recipes are for hosts that cannot, such as the stock UI Builder
server.

## Who owns them

**The catalog that owns the component.** Since the catalog cutover
([UI_BUILDER_CATALOG_CUTOVER.md](UI_BUILDER_CATALOG_CUTOVER.md)), a catalog publishes its own
vocabulary, and a recipe is part of it: only that catalog has the component on its classpath to
capture and prove the recipe against. The builder ships **no** recipes.

A catalog declares its book in `ui-builder.policy.json` as `remoteJson`. compose-ai-tools copies it
verbatim into the published `ui-builder.json` as `statusSemantics.remoteJson`, as it does
`designTokens`, and the served catalog carries it. The export reads it from the design's catalog:

```kotlin
RemoteDocumentJsonExporter.export(document, catalog) // RemoteJsonRecipeBook.of(catalog.statusSemantics)
```

A catalog with no book, or a component with no recipe, is refused with the node's path, never
dropped or approximated. A malformed book refuses the export and names the catalog.

`remote-m3`'s book, its native captures and its pixel comparison are in yschimke/remote-m3-catalog
(`remote-catalog/ui-builder.policy.json`, `docs/REMOTE_JSON_RECIPES.md`).

## The format

`{"schema": "compose-ui-builder-remote-json-recipes/v1", "colors": {…}, "recipes": {"<builder id>": {…}}}`.
`RemoteJsonRecipeBook` documents each key. In short, a recipe names the authored `properties` it
reads by kind, its `slots` (axis, the `context` given to children, `empty` where there is no
evidence yet), its `events` (with `writesBack` for a two-way binding and `actions` for the
component's own tap), the named `states` properties follow, root `declare` operations such as
`colorTween`s, and a `body` template. Placeholders and directives fill the template from the node.

### Placeholders (inside strings)

| Placeholder | Writes |
| --- | --- |
| `{{color:k}}` | the resource name of the book's colour `k`, declared on use |
| `{{local:n}}` | a name unique to this instance |
| `{{fraction:p}}` | Boolean `p` as a 0..1 float expression |
| `{{number:p}}` | number `p`'s literal, or `@name` for number state (the state `states` maps `p` to wins over the `|default`). A domain-qualified name is read through a float `variable` alias, since the expression tokenizer stops at `:`; `$number` in dp scales it the same way |
| `{{string:p}}` | string `p`'s literal text |
| `{{json:p}}` | the same, escaped for the inside of a JSON string, such as a host action's payload |

All but `color` and `local` take a default after `|`, written when the property is unset:
`{{number:min|0}}`, `{{string:entityId|}}`. Without one an unset property is refused.

### Directives (an object whose only key, beside its arguments, is the directive)

| Directive | Reads | Example |
| --- | --- | --- |
| `$dp` | a template length or float expression, scaled to pixels | `{"$dp": 8}`, `{"$dp": "12 + {{fraction:checked}}"}` |
| `$number` | an `int`/`float` property as written, or in pixels with `"unit": "dp"`; number state as `@name` | `{"$number": "fontSize", "unit": "dp", "default": {"$dp": 12}}` |
| `$int` | an `int` literal, or a `float` one holding a whole number (`1.0`) | `{"$int": "maxLines"}` |
| `$text` | a string literal or string state | `{"$text": "status"}` |
| `$color` | a `#RRGGBB`/`#AARRGGBB` literal held as `string` or `color`; with `"as": "reference"` declared as a colour resource and written `@colors.<name>` (what `colorTween` takes). Theme tokens and bindings are refused | `{"$color": "color", "default": "#FFFFFFFF"}` |
| `$fraction` | a Boolean literal (`1`/`0`) or bool state (`@name`) | `{"$fraction": "isOn", "default": 0}` |
| `$context` | what an enclosing recipe's slot provides | `{"$context": "contentColor", "default": "#FFFFFFFF"}` |
| `$switch` | the case an `enum`, `string` or `bool` literal names (`"true"`/`"false"`); `default` names the case for an unset property, `else` is the template for a value no case names; a `null` case writes nothing (key left out, array entry dropped) | `{"$switch": "showName", "cases": {"true": {…}, "false": null}, "default": "true"}` |
| `$slot`, `$modifiers`, `$event` | in an array: a slot's children, the authored modifiers, an event's `onClick` | `{"$event": "click"}` |
| `$spread` | in an object: merges the object its template yields | |

Every directive but `$dp`, `$slot`, `$modifiers`, `$event` and `$switch` takes `default`, the
template written when the property is unset; with none the key is left out (`$int`, `$number`,
`$color`, `$context`) or the property is refused (`$text`, `$fraction`).

### States built from a property

`states` maps a property to a state name template:

```json
"states": {"isOn": "{{string:entityId}}.is_on", "status": "{{string:entityId}}.state"}
```

While every property the name reads is set and not blank, `$text`, `$fraction`, `$number`,
`{{fraction:…}}` and `{{number:…}}` read that named state instead of the property. The engine
declares it once, under that name verbatim, exactly as it declares a document's own state (an
`HA:…` domain-qualified name included): a `bool` as a 0/1 integer resource, a `string` as a
`mutableString`, an `int` or `float` as a float variable. It starts at the property's literal, or
the reading directive's `default` when the property is unset, and is reported in the export's
`stateKinds`. A document that declares the name already keeps its declaration; one that declares
it as another kind is refused. A property the recipe maps to a state must be a literal: binding it
to a state as well is refused. This restates components that bind state themselves, such as
`HaCardStatusChip(entityId = …)` (`LiveValues.isOn(entity, isOn)`), without the design declaring it.

### A component's own tap: host actions

An event's `actions` are action templates, expanded like the body, that the component itself runs
on a tap; they come before the authored actions in the same `onClick`. Combined with `$switch`
(`else`, `null` cases) they choose what the component sends:

```json
"events": {"click": {"actions": [
  {"$switch": "entityId", "cases": {"": null}, "default": "", "else":
    {"type": "hostAction", "name": "ha.entity_action",
     "value": "{\"entityId\":\"{{json:entityId}}\",\"action\":\"{{json:action}}\"}"}}
]}}
```

The stock authoring parser reads `{"type": "hostAction", "name": n, "value": "<text>"}` as
`HostAction(n, STRING_TYPE, textId)`, the operation `hostAction(n.rs, value.rs)` writes in the
Kotlin lane, and `{"type": "hostAction", "name": n}` as `hostAction(n.rs)`. So the JSON lane now
writes text and bare host actions, a recipe's and authored ones alike. It parses a value as text
whatever `actionType` says, so a whole-number or decimal value is refused rather than sent as its
digits; so is a value read from state, as in the other lanes. Id actions (`actionId`/`metadataId`,
a launcher widget's) are not written.

## What the engine lowers itself

Box, Row, Column, `layout/collapsible-row` and `layout/collapsible-column` (AndroidX's
`collapsibleRow`/`collapsibleColumn`), and a node's `weight` as its share of the enclosing row or
column (a loop's rows and a component instance's body take the axis of the container written for
them).

## Tests here

`RemoteDocumentJsonRecipesTest` runs the engine on
[`fixtures/ui-builder/remote-json-recipes-test-v1.json`](fixtures/ui-builder/remote-json-recipes-test-v1.json),
a copy of remote-m3-catalog's book kept as a test fixture, and `RemoteJsonRecipeCompileTest`
compiles its output with the released compiler. `RemoteJsonRecipeDirectivesTest` runs the
directives above on a small book shaped like `ha-cards`' (`HaCardsRecipeFixtures.kt`: text with
`fontSize`/`fontWeight`/`color`, a status chip bound by `entityId`, a bar meter, a button with
`showName` and host actions), whose output the compile test compiles too. None of them proves a
recipe against its component; that is the catalog's test.
