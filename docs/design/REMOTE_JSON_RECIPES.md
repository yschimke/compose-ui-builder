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
`colorTween`s, an optional `unwrap`, and a `body` template. Placeholders and directives fill the
template from the node.

### Placeholders (inside strings)

| Placeholder | Writes |
| --- | --- |
| `{{color:k}}` | the resource name of the book's colour `k`, declared on use |
| `{{local:n}}` | a name unique to this instance |
| `{{fraction:p}}` | Boolean `p` as a 0..1 float expression |
| `{{number:p}}` | number `p`'s literal, or `@name` for number state (the state `states` maps `p` to wins over the `|default`). A domain-qualified name is read through a float `variable` alias, since the expression tokenizer stops at `:`; `$number` in dp scales it the same way |
| `{{string:p}}` | string `p`'s literal text |
| `{{json:p}}` | the same, escaped for the inside of a JSON string, such as a host action's payload |
| `{{reading:p}}` | number `p` as a reading's text: a whole number bare (`46`), any other as written (`21.5`) |
| `{{dp:N}}` | the length `N` (a literal, `0.5` and `-12` included) in pixels at the document's density, for inside a float expression |

All but `color` and `local` take a default after `|`, written when the property is unset:
`{{number:min|0}}`, `{{string:entityId|}}`. Without one an unset property is refused. `dp`
reads no property and takes none.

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
| `$switch` | the case an `enum`, `string` or `bool` literal names (`"true"`/`"false"`), or with `"source": "context"` the value the innermost enclosing slot's context gives that key; `default` names the case for an unset property, `else` is the template for a value no case names; a `null` case writes nothing (key left out, array entry dropped), and in an array a case that is an array writes its entries in its place | `{"$switch": "showName", "cases": {"true": {…}, "false": null}, "default": "true"}`, `{"$switch": "cardChrome", "source": "context", "default": "true", "cases": {"true": [{"clip": …}, {"background": …}], "false": []}}` |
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

A state may instead be `{"name": template, "initial": template}`: a string state the component
seeds itself, such as `HaCardMetric`'s `"<value> <unit>"` or a gauge's reading text. It needs no
property of its own, starts at the expanded `initial`, and is read with `$text` under its key.

### Unwrapping a holder

`"unwrap": {"slot": "content", "components": ["ha-cards/tile", …]}` lowers a node whose slot holds
exactly one of those components as that child alone, with the holder's authored modifiers before the
child's. Anything else in the slot is lowered by the recipe's `body`. This restates a holder that
only passes a whole card through, such as a dashboard card holding a tile that draws its own
chrome.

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

A row's `horizontalArrangement` and a column's `verticalArrangement` (`start`/`top`, `center`,
`end`/`bottom`, `spaceBetween`, `spaceAround`, `spaceEvenly`), collapsible ones included, are written
as the main-axis value the player reads (a row's `horizontalAlignment`, a column's
`verticalAlignment`). An aligned arrangement keeps its `horizontalSpacingDp`/`verticalSpacingDp` as
`spacedBy`; a `space*` one places its children by itself and writes no gap, as the canvas and the
Kotlin lane ignore it there. Any other value is refused with its path.

A box's `contentAlignment` (`topStart` … `bottomEnd`) is written as the box's two alignments.

An `asset/image` becomes the state profile's `image` component (compose-ai-tools'
`remotecompose-json`, after 2.113.4): its picture is declared once in `resources.bitmaps` as
`{"base64": …}` and drawn with `"bitmap": "@bitmaps.<name>"`, `contentScale` as the builder names it
(`crop` by default, as the canvas draws it) and its `contentDescription`. An embedded asset's bytes
come from the document; an uploaded one's from the host, through the `WidgetAssetBytes` the export
is handed (the server reads its asset store). A picture with no readable bytes, or one that is not a
PNG or JPEG, is refused by key.

Modifiers: `offset` (dp to pixels), `alpha`, `background` and the `remoteCall` `graphicsLayer`, with
every attribute the state profile maps (`scaleX`/`Y`, `rotationX`/`Y`/`Z`, `transformOriginX`/`Y`,
`translationX`/`Y`/`Z`, `shadowElevation`, `alpha`, `cameraDistance`), all written as given — layer
translations are pixels, as the editor and the Kotlin lane draw them. An unsaid transform origin is
written centred, as `RemoteModifier.graphicsLayer` writes it, since the operation's own default is
the top start. A `background` theme colour (`{"type": "colorToken", "value": "accent"}`) reads the
catalog's theme as its recipe book's `colors` declare it (`transparent` needs no entry); a token the
book does not declare is refused with the list it does.

A modifier value may be computed (`expr`, `system`, a `state` read): it is evaluated at the design's
preview state, fixed time and device, as the canvas draws it, so the played document holds the
still frame a PNG is. Lowering such a value to a player expression, so that it follows the host's
state, is the gap left; the Kotlin lane writes it live.

A `draw/canvas` and its `ops` become a `canvas` and its `commands`, the inverse of
`RemoteJsonImporter`:

| Operation | Command |
| --- | --- |
| `draw/rect` | `drawRect`, or `drawRoundRect` with `cornerRadiusDp` |
| `draw/oval` | `drawOval` |
| `draw/arc` | `drawArc` (not `useCenter`: the command has no pie-slice form) |
| `draw/circle` | `drawCircle` |
| `draw/line` | `drawLine` |
| `draw/text` | `drawTextAnchored`, `align`/`verticalAlign` as `panX`/`panY` |
| `draw/clip` | `save` { `clipRect`, its ops } (not `exclude`, not `pathData`) |
| `draw/group` | `save` { `translate`, `rotate`, `scale` about the pivot, its ops } |

Each operation is preceded by the `paint` ops it needs that differ from the paint the player
carries (it is not reset between operations or canvases): `color`, then `alpha` (a colour resets
the player's alpha), `style`, a stroke's `strokeWidth`/`strokeCap`/`strokeJoin`, a text's
`textSize`, and a gradient (`linearGradient` for `horizontal`/`vertical`, `radialGradient`,
`sweepGradient`, laid across the drawing area) or `shader: 0` to clear one. After a clip or group the
carried paint is unknown and the next operation sets all it needs. Lengths are pixels at the
captured density; a `textSizeSp` is scaled by the density like `$dp`, not by the player's font
scale. A canvas with a viewport draws its operations in viewport units inside a `save` that scales
them onto the canvas (`fit` and `fill` centred, `fill` clipped to the canvas, `stretch` per axis),
from the canvas's stated size, or `componentWidth()`/`componentHeight()` when it is measured. Absent
geometry takes the canvas's defaults, a stroked shape with no box inset by half its stroke.

A number may be a literal or a declared float state (`@name`); colours are `#RRGGBB`/`#AARRGGBB`
literals or `transparent`; text is a literal or a declared string state. Formulas, theme colours,
blend modes, the `decal` tile mode, and `draw/path`, `draw/polyline`, `draw/morph`,
`draw/text-circle`, `draw/text-path`, `draw/if` and `draw/repeat` are refused with their path.
`RemoteJsonCanvasRoundTripTest` exports canvases, imports them again and compares the operations.

## Tests here

`RemoteDocumentJsonRecipesTest` runs the engine on
[`fixtures/ui-builder/remote-json-recipes-test-v1.json`](fixtures/ui-builder/remote-json-recipes-test-v1.json),
a copy of remote-m3-catalog's book kept as a test fixture, and `RemoteJsonRecipeCompileTest`
compiles its output with the released compiler. `RemoteJsonRecipeDirectivesTest` runs the
directives above on a small book shaped like `ha-cards`' (`HaCardsRecipeFixtures.kt`: text with
`fontSize`/`fontWeight`/`color`, a status chip bound by `entityId`, a bar meter, a button with
`showName` and host actions), whose output the compile test compiles too. None of them proves a
recipe against its component; that is the catalog's test.
