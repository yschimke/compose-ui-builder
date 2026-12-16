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
evidence yet), its `events` (with `writesBack` for a two-way binding), root `declare` operations
such as `colorTween`s, and a `body` template. Placeholders (`{{color:k}}`, `{{local:n}}`,
`{{fraction:p}}`) and directives (`$dp`, `$text`, `$int`, `$fraction`, `$context`, `$switch`,
`$slot`, `$modifiers`, `$event`, `$spread`) fill the template from the node.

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
compiles its output with the released compiler. Neither proves a recipe against its component;
that is the catalog's test.
