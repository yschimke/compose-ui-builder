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

## Tests here

`RemoteDocumentJsonRecipesTest` runs the engine on
[`fixtures/ui-builder/remote-json-recipes-test-v1.json`](fixtures/ui-builder/remote-json-recipes-test-v1.json),
a copy of remote-m3-catalog's book kept as a test fixture, and `RemoteJsonRecipeCompileTest`
compiles its output with the released compiler. Neither proves a recipe against its component;
that is the catalog's test.
