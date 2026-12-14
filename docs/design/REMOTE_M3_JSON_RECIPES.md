# Remote JSON recipes for `remote-m3`

The JSON export lane (`RemoteDocumentJsonExporter` → `remotecompose-json` → `.rc`) runs on a plain
JVM, where `androidx.wear.compose.remote:remote-material3` cannot run: the library is Android-only.
A catalog component therefore reaches that lane only through a **recipe**: authoring JSON that
restates what the real component writes. The compile lane (`RemoteContentEmitter`) still calls the
real components; recipes are for hosts that cannot, such as the stock UI Builder server.

Recipes are data. The built-in `remote-m3` catalog's are in
[`fixtures/ui-builder/remote-m3-json-recipes-v1.json`](fixtures/ui-builder/remote-m3-json-recipes-v1.json),
read through `RemoteMaterial3.jsonRecipes`; the format is documented on `RemoteJsonRecipeBook`, so a
catalog can ship its own beside its components. A component, property, style, slot or event with no
recipe is refused with its path, never dropped or approximated.

## What has a recipe

| Component | Reads | Notes |
| --- | --- | --- |
| `remote-m3/remote-text` | `text` (literal or string state), `style` (`titleLarge`, `titleMedium`, `bodyLarge`, `bodyMedium`, `labelMedium`), `maxLines` | Colour, line count and overflow come from the enclosing slot, as `LocalContentColor` and the label's text configuration do. Other type roles are refused until captured. |
| `remote-m3/remote-card` | `content`, `click` | |
| `remote-m3/remote-switch-button` | `checked` (literal or bool state), `label`, `checkedChange` | Reading design state writes the change back, as the Kotlin export does. `icon` and `secondaryLabel` content is refused. |

The exporter also lowers `layout/collapsible-row` and `layout/collapsible-column` (AndroidX's
`collapsibleRow`/`collapsibleColumn`), and a node's `weight` as its share of the enclosing row or
column.

The switch's colours follow `checked` through `colorTween`, the `compose-preview-state-v1` operation
added in compose-ai-tools 2.111.0 for this (`ColorExpression tween(from, to, fraction)`, as the
component writes it).

## Evidence

[`evidence/remote-m3-json-recipes/`](evidence/remote-m3-json-recipes/) holds the native documents
the recipes were read from, captured with `captureSingleRemoteDocument` under Robolectric
(`M3CaptureTest.kt.txt`, run in homeassistant-remotecompose's `rc-converter` host tests with
`remote-material3` added). Values were read operation by operation: each type role's size, weight,
letter spacing, line height and font axes, the card's and switch's container, padding and minimum
height, the switch's canvas, and the theme colours with their `USER:WearM3.*` names.

Both documents were then played by compose-ai-tools' JVM player (`rc-render-jvm`) at density 1 and
compared pixel by pixel ([`renders/`](evidence/remote-m3-json-recipes/renders/): native above, recipe
below).

| Document | Differing pixels (> 8/255) | Where |
| --- | --- | --- |
| Card with three styled texts and a switch (`capture-card`) | 273 of 192,000 | The rounded corners of the card and the switch, and the edge of the thumb. Every text pixel is equal. |
| Switch bound to `HA:light.kitchen.is_on`, on | 178 of 192,000 | Corners and the thumb edge |
| Switch, off | 164 of 192,000 | Corners |

`RemoteDocumentJsonRecipesTest` pins the values in the exported JSON; `RemoteM3RecipeProofTest`
compiles the fixtures with the released compiler and compares their text and colours with the
native captures.

## Known gaps

Each recipe lists its own under `gaps`:

- The containers are a clipped background, where the components draw a round rect with
  `drawWithContent`: AndroidX's authoring JSON writes an empty `drawWithContent`. The shape is the
  same, and the corners anti-alias differently.
- The switch has no merged `SWITCH` semantics: the authoring JSON's `semantics` modifier has no role
  or merge mode.
- The card's own no-op click is written only when the design binds `click`.
- Only the default (dark) `RemoteMaterialTheme` colours are covered.
