package ee.schimke.composeai.uibuilder

import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import ee.schimke.composeai.uibuilder.export.UiBuilderNode
import ee.schimke.composeai.uibuilder.export.WearWidgetCodeExporter
import ee.schimke.composeai.uibuilder.export.WearWidgetScaffoldSize
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * What the generated file has to be true of *as a file*, on a design larger than either shipped
 * template (a nested column and row on a literal vertical gradient), so the emitter's import and
 * line-length budgets are exercised. A test rather than a template: it answers a generator
 * question.
 */
val WearWidgetGeneratedSourceQualityTest by testSuite {
  test("an interesting large widget generates a file that keeps the emitter's own budgets") {
    val source = generate()

    val long = source.lines().filter { it.length > MAX_LINE }
    assertTrue(long.isEmpty(), "over $MAX_LINE columns:\n${long.joinToString("\n")}")
  }

  /** The direction the design does not use is not imported; the one it does, is. */
  test("a vertical gradient imports the vertical factory alone") {
    val source = generate()

    assertTrue("import androidx.glance.wear.verticalGradient" in source, source)
    assertFalse("import androidx.glance.wear.horizontalGradient" in source, source)
  }

  /**
   * A widget's canvas is its `WearWidgetParams`; a preview `device` would draw it at phone size
   * instead of its authored frame.
   */
  test("the generated preview names no device") {
    val source = generate()

    assertTrue("@Preview(name = \"Squircle Preview\")" in source, source)
    assertFalse("device =" in source, source)
  }

  /**
   * One preview per shape, not one per footprint: `@PreviewParameter` would unroll every provider
   * value. Sizes still come from the shipped provider, picked by width rather than yield order.
   */
  test("each generated preview is one, at the container's own footprint") {
    val source = generate()

    assertFalse("@PreviewParameter" in source, source)
    assertFalse("import androidx.compose.ui.tooling.preview.PreviewParameter" in source, source)
    assertTrue(
      "SquircleLargeWidgetPreviewParams().values.maxBy { it.widthDp }" in source,
      source,
    )
    assertTrue(
      "RectangularLargeWidgetPreviewParams().values.maxBy { it.widthDp }" in source,
      source,
    )
  }

  /**
   * The rectangular frame is generated beside the squircle (the canvas default), since the
   * rectangular render is the recommended widget-picker image
   * (yschimke/compose-preview-server#587). Both come from the shipped size-specific providers.
   */
  test("the file previews the widget in both host container shapes") {
    val source = generate()

    assertTrue("@Preview(name = \"Squircle Preview\")" in source, source)
    assertTrue("fun ActivitySummaryWidgetSquirclePreview() =" in source, source)
    assertTrue("@Preview(name = \"Rectangular Preview\")" in source, source)
    assertTrue("fun ActivitySummaryWidgetRectangularPreview() =" in source, source)
    assertTrue(
      "import androidx.glance.wear.tooling.preview.SquircleLargeWidgetPreviewParams" in source,
      source,
    )
    assertTrue(
      "import androidx.glance.wear.tooling.preview.RectangularLargeWidgetPreviewParams" in source,
      source,
    )
    // The all-sizes providers stay out: a design is authored at one container size, and previewing
    // a Large design at the Small footprint would show a frame nobody drew.
    assertFalse("AllWidgetPreviewParams" in source, source)
  }

  /**
   * A `#RRGGBB` colour is emitted opaque, since `Color` reads ARGB (six digits would be alpha
   * `0x00`). Both widths pinned: six gets the alpha, eight is left alone.
   */
  test("a six-digit colour is emitted opaque and an eight-digit one is left alone") {
    val source = generate(colourDocument())

    assertTrue("Color(0xFF1DB954)" in source, source)
    assertTrue("Color(0xFFFFFFFF)" in source, source)
    assertTrue("Color(0x80123456)" in source, source)
    // The transparent form a six-digit splice would produce.
    assertFalse("Color(0x1DB954)" in source, source)
    assertFalse("Color(0xFFFF80123456)" in source, source)
  }

  /**
   * A widget's typefaces go into the document by name: `RemoteMaterialTheme`'s typography with each
   * named role on `RemoteFontFamily.Named("google:…")`, resolved by the player; no provider in the
   * generated widget.
   */
  test("a widget's typefaces are written into RemoteMaterialTheme by name") {
    val document = activitySummaryDocument()
    val rootId = document.roots.single()
    val root = document.nodes.getValue(rootId)
    val themed =
      document.copy(
        id = "typeface-widget",
        nodes =
          document.nodes +
            (rootId to
              root.copy(
                properties =
                  JsonObject(
                    root.properties +
                      ("themeTitleTypeface" to
                        JsonObject(
                          mapOf(
                            "type" to JsonPrimitive("string"),
                            "value" to JsonPrimitive("Syne"),
                          ),
                        )),
                  ),
              )),
      )
    val source = generate(themed)

    assertTrue("RemoteMaterialTheme(\n        typography =\n" in source, source)
    assertTrue(
      "titleLarge = titleLarge.copy(fontFamily = RemoteFontFamily.Named(\"google:Syne\"))," in
        source,
      source,
    )
    assertFalse("displayLarge = " in source, source)
    assertTrue("import androidx.compose.remote.creation.compose.text.RemoteFontFamily" in source)
    assertFalse("RemoteFontFamily" in generate(), "an untyped widget names no family")
  }

  /**
   * A widget's default text role ([ThemeTextStyle]) is provided inside `RemoteMaterialTheme`, over
   * its own `bodyLarge`, so a `RemoteText` with no style takes it.
   */
  test("a widget's default text role is provided inside RemoteMaterialTheme") {
    val document = activitySummaryDocument()
    val rootId = document.roots.single()
    val root = document.nodes.getValue(rootId)
    val themed =
      document.copy(
        id = "text-style-widget",
        nodes =
          document.nodes +
            (rootId to
              root.copy(
                properties =
                  JsonObject(
                    root.properties +
                      ("themeTextStyle" to
                        JsonObject(
                          mapOf(
                            "type" to JsonPrimitive("enum"),
                            "value" to JsonPrimitive("headlineSmall"),
                          ),
                        )),
                  ),
              )),
      )
    val source = generate(themed)

    // Wear has no headline roles; the matching title role stands in, as on the canvas.
    assertTrue(
      "    RemoteMaterialTheme {\n        ProvideRemoteTextStyle(RemoteMaterialTheme.typography.titleSmall) {\n" in
        source,
      source,
    )
    assertTrue("import androidx.wear.compose.remote.material3.ProvideRemoteTextStyle" in source)
    assertFalse("ProvideRemoteTextStyle" in generate(), "a widget with no role provides none")
  }

  /**
   * A row's own alignment reaches the generated `RemoteRow`, centre included: the canvas defaults
   * rows to `CenterVertically` while `RemoteRow` defaults to `Top`, so centre must be written
   * explicitly.
   */
  test("a row carries the alignment the canvas gives it") {
    val source = generate(rowAlignmentDocument())

    assertTrue("verticalAlignment = RemoteAlignment.CenterVertically" in source, source)
  }

  /** A row that asks for `top` matches RemoteRow's own default, so it writes nothing. */
  test("a top-aligned row writes no alignment argument") {
    val source = generate(rowAlignmentDocument(alignment = "top"))

    assertFalse("verticalAlignment" in source, source)
  }
}

/** ktfmt's default, which the emitter says it writes to. */
private const val MAX_LINE = 100

/** The sample module the written file is compiled and rendered in. */
private const val PACKAGE_NAME = "com.example.wearwidget"

/**
 * The generated source is also written beside the two samples', as the fixture
 * `:samples:wear-widget` (yschimke/compose-ai-tools) compiles and renders.
 */
private fun generate(document: UiBuilderDocument = activitySummaryDocument()): String {
  val result = WearWidgetCodeExporter.export(document, PACKAGE_NAME)
  val source =
    when (result) {
      is WearWidgetCodeExporter.Result.Emitted -> result.source
      is WearWidgetCodeExporter.Result.Refused -> throw AssertionError("refused: ${result.reasons}")
    }
  val directory = Path.of("build", "generated-widget-source")
  Files.createDirectories(directory)
  // Named from the document, so a second design written through here cannot overwrite the
  // activity-summary file the samples are compared against.
  val name = if (document.id == "activity-summary") "ActivitySummaryWidget" else document.id
  Files.writeString(directory.resolve("$name.kt"), source)
  return source
}

/** One text per colour spelling the validator admits, on the Large container. */
private fun colourDocument(): UiBuilderDocument {
  val nodes =
    listOf(
      UiBuilderNode(
        id = "wear-widget-large",
        componentId = WearWidgetScaffoldSize.Large.componentId,
        slots = mapOf("content" to listOf("stack")),
      ),
      UiBuilderNode(
        id = "stack",
        componentId = "layout/column",
        modifiers = JsonArray(listOf(modifier("fillMaxSize"))),
        slots = mapOf("children" to listOf("six", "white", "eight")),
      ),
      text("six", "Six", size = 12, color = "#1DB954"),
      text("white", "White", size = 12, color = "#FFFFFF"),
      text("eight", "Eight", size = 12, color = "#80123456"),
    )
  return UiBuilderDocument(
    schema = "compose-ui-builder-document/v1-candidate",
    id = "colour-widths",
    title = "Colour widths",
    revision = 0,
    catalogPin = JsonObject(emptyMap()),
    environment = JsonObject(emptyMap()),
    stateVariables = JsonObject(emptyMap()),
    roots = listOf("wear-widget-large"),
    nodes = nodes.associateBy(UiBuilderNode::id),
  )
}

/** A row on the Large container, with only the node's own alignment to go on. */
private fun rowAlignmentDocument(alignment: String? = null): UiBuilderDocument {
  val nodes =
    listOf(
      UiBuilderNode(
        id = "wear-widget-large",
        componentId = WearWidgetScaffoldSize.Large.componentId,
        slots = mapOf("content" to listOf("bar")),
      ),
      UiBuilderNode(
        id = "bar",
        componentId = "layout/row",
        properties =
          JsonObject(
            buildMap {
              alignment?.let {
                put("verticalAlignment", literalWearWidgetGeneratedSourceQuality("enum", it))
              }
            },
          ),
        modifiers = JsonArray(listOf(modifier("fillMaxSize"))),
        slots = mapOf("children" to listOf("label")),
      ),
      text("label", "Nightcall", size = 14),
    )
  return UiBuilderDocument(
    schema = "compose-ui-builder-document/v1-candidate",
    id = "row-alignment",
    title = "Row alignment",
    revision = 0,
    catalogPin = JsonObject(emptyMap()),
    environment = JsonObject(emptyMap()),
    stateVariables = JsonObject(emptyMap()),
    roots = listOf("wear-widget-large"),
    nodes = nodes.associateBy(UiBuilderNode::id),
  )
}

private fun activitySummaryDocument(): UiBuilderDocument {
  val nodes =
    listOf(
      UiBuilderNode(
        id = "wear-widget-large",
        componentId = WearWidgetScaffoldSize.Large.componentId,
        slots = mapOf("content" to listOf("root-box"), "background" to listOf("bg-gradient")),
      ),
      UiBuilderNode(
        id = "bg-gradient",
        componentId = "shape/linear-gradient",
        properties =
          JsonObject(
            mapOf(
              "startColor" to literalWearWidgetGeneratedSourceQuality("color", "#FF00363D"),
              "endColor" to literalWearWidgetGeneratedSourceQuality("color", "#FF004F58"),
              "direction" to literalWearWidgetGeneratedSourceQuality("enum", "topToBottom"),
            ),
          ),
      ),
      UiBuilderNode(
        id = "root-box",
        componentId = "layout/box",
        modifiers = JsonArray(listOf(modifier("fillMaxSize"))),
        slots = mapOf("children" to listOf("stack")),
      ),
      UiBuilderNode(
        id = "stack",
        componentId = "layout/column",
        properties =
          JsonObject(
            mapOf(
              "verticalSpacingDp" to literalWearWidgetGeneratedSourceQuality("float", 2),
              "alignment" to literalWearWidgetGeneratedSourceQuality("enum", "center"),
            ),
          ),
        modifiers = JsonArray(listOf(modifier("fillMaxWidth"))),
        slots = mapOf("children" to listOf("day", "reading-row", "goal")),
      ),
      text("day", "TUESDAY", size = 12, color = "#FF9BE7F0", fullWidth = true),
      UiBuilderNode(
        id = "reading-row",
        componentId = "layout/row",
        properties =
          JsonObject(
            mapOf("horizontalSpacingDp" to literalWearWidgetGeneratedSourceQuality("float", 6)),
          ),
        modifiers = JsonArray(listOf(modifier("fillMaxWidth"))),
        slots = mapOf("children" to listOf("steps", "unit")),
      ),
      text("steps", "8,412", size = 32, colorToken = "onSurface"),
      text("unit", "steps", size = 13, color = "#FF9BE7F0"),
      text("goal", "68% of daily goal", size = 11, color = "#FFB8C8CB", fullWidth = true),
    )
  return UiBuilderDocument(
    schema = "compose-ui-builder-document/v1-candidate",
    id = "activity-summary",
    title = "Activity summary · ${WearWidgetScaffoldSize.Large.label}",
    revision = 0,
    catalogPin = JsonObject(emptyMap()),
    environment = JsonObject(emptyMap()),
    stateVariables = JsonObject(emptyMap()),
    roots = listOf("wear-widget-large"),
    nodes = nodes.associateBy(UiBuilderNode::id),
  )
}

private fun text(
  id: String,
  value: String,
  size: Int,
  color: String? = null,
  colorToken: String? = null,
  fullWidth: Boolean = false,
): UiBuilderNode =
  UiBuilderNode(
    id = id,
    componentId = "m3/text",
    properties =
      JsonObject(
        buildMap {
          put("text", literalWearWidgetGeneratedSourceQuality("string", value))
          put("fontSizeSp", literalWearWidgetGeneratedSourceQuality("float", size))
          color?.let { put("color", literalWearWidgetGeneratedSourceQuality("color", it)) }
          colorToken?.let {
            put("color", literalWearWidgetGeneratedSourceQuality("colorToken", it))
          }
          if (fullWidth) {
            put("textAlign", literalWearWidgetGeneratedSourceQuality("enum", "center"))
            put("maxLines", literalWearWidgetGeneratedSourceQuality("int", 1))
          }
        },
      ),
    modifiers =
      if (fullWidth) JsonArray(listOf(modifier("fillMaxWidth"))) else JsonArray(emptyList()),
  )

private fun literalWearWidgetGeneratedSourceQuality(type: String, value: String): JsonObject =
  JsonObject(mapOf("type" to JsonPrimitive(type), "value" to JsonPrimitive(value)))

private fun literalWearWidgetGeneratedSourceQuality(type: String, value: Int): JsonObject =
  JsonObject(mapOf("type" to JsonPrimitive(type), "value" to JsonPrimitive(value)))

private fun modifier(type: String): JsonObject = JsonObject(mapOf("type" to JsonPrimitive(type)))
