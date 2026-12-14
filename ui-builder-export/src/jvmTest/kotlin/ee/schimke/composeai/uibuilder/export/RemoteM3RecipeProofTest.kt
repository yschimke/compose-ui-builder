package ee.schimke.composeai.uibuilder.export

import androidx.compose.remote.core.Operation
import androidx.compose.remote.core.RemoteComposeBuffer
import ee.schimke.composeai.remotecompose.json.RemoteComposeJson
import java.io.File
import kotlin.test.*
import kotlinx.serialization.json.*

/**
 * The `remote-m3` recipes compiled by the released compiler, against what the real components wrote
 * (`docs/design/evidence/remote-m3-json-recipes/native`, captured by `M3CaptureTest.kt.txt` there).
 * The pixel comparison is recorded in `docs/design/REMOTE_M3_JSON_RECIPES.md`.
 */
class RemoteM3RecipeProofTest {
  private val native = File("../docs/design/evidence/remote-m3-json-recipes/native")

  private fun compile(document: UiBuilderDocument): ByteArray {
    val result = RemoteDocumentJsonExporter.export(document)
    assertIs<RemoteDocumentJsonExporter.Result.Emitted>(result, "$result")
    return RemoteComposeJson.compile(result.source)
  }

  private fun operations(document: ByteArray): List<JsonObject> = buildList {
    fun walk(value: JsonElement) {
      when (value) {
        is JsonObject -> {
          if ("type" in value) add(value)
          value.values.forEach(::walk)
        }
        is JsonArray -> value.forEach(::walk)
        else -> Unit
      }
    }
    walk(RemoteComposeJson.dumpToJsonObject(document)["operations"]!!)
  }

  private fun List<JsonObject>.ofType(type: String) = filter {
    it["type"]?.jsonPrimitive?.contentOrNull == type
  }

  /**
   * Every operation as remote-core prints it, canvas operations included: the document dump leaves
   * out those a layout component draws, such as the card's container.
   */
  private fun listing(document: ByteArray): List<String> {
    val operations = ArrayList<Operation>()
    RemoteComposeBuffer.fromInputStream(document.inputStream()).inflateFromBuffer(operations)
    return operations.flatMap { it.deepToString("").lines() }.map(String::trim)
  }

  /** Each text's size, weight, alignment and flags, in document order. */
  private fun texts(operations: List<JsonObject>) =
    operations.ofType("CORE_TEXT").map { text ->
      listOf("fontSize", "fontWeight", "textAlign", "flags").map { text[it].toString() }
    }

  /** The named colours, by name, with their values. */
  private fun namedColors(listing: List<String>): Map<String, String> {
    val values =
      listing
        .mapNotNull { Regex("""ColorConstant\[(\d+)] = (0x[0-9a-f]+)""").matchEntire(it) }
        .associate { it.groupValues[1] to it.groupValues[2] }
    return listing
      .mapNotNull { Regex("""VariableName\[(\d+)] = "(.+)" type=2""").matchEntire(it) }
      .associate { it.groupValues[2] to values.getValue(it.groupValues[1]) }
  }

  private fun count(listing: List<String>, operation: String) = listing.count {
    it.startsWith("$operation ")
  }

  @Test
  fun `the card's texts are the ones the components write`() {
    val expected = texts(operations(File(native, "capture-card.rc").readBytes()))
    assertEquals(4, expected.size)
    assertEquals(expected, texts(operations(compile(remoteM3CaptureCard()))))
  }

  @Test
  fun `each type role is the one the component writes`() {
    for (style in listOf("titleLarge", "titleMedium", "bodyMedium", "labelMedium")) {
      val expected = texts(operations(File(native, "text-$style.rc").readBytes()))
      val card = texts(operations(compile(remoteM3CaptureCard())))
      assertTrue(expected.single() in card, "$style: $expected not in $card")
    }
  }

  @Test
  fun `theme colours keep the component's names and values`() {
    val expected = namedColors(listing(File(native, "capture-card.rc").readBytes()))
    assertEquals(7, expected.size, "$expected")
    val recipe = namedColors(listing(compile(remoteM3CaptureCard()))) - "__rc_transparent"
    assertEquals(expected, recipe)
  }

  @Test
  fun `the switch draws what the component draws`() {
    val expected = listing(File(native, "switch-bound.rc").readBytes())
    val recipe = listing(compile(remoteM3CaptureCard(bound = true)))
    // The switch's container is a clipped background in the recipe, not a drawn round rect.
    assertEquals(count(expected, "DrawRoundRect") - 1, count(recipe, "DrawRoundRect"))
    assertEquals(count(expected, "DrawCircle"), count(recipe, "DrawCircle"))
    assertEquals(count(expected, "DrawLine"), count(recipe, "DrawLine"))
    val tweens = { l: List<String> ->
      l.count { Regex("""ColorExpression\[\d+] = tween\(.*""").matches(it) }
    }
    assertEquals(6, tweens(expected))
    assertEquals(tweens(expected), tweens(recipe))
  }

  @Test
  fun `every recipe fixture compiles`() {
    listOf(
        remoteM3CaptureCard(),
        remoteM3CaptureCard(density = 2),
        remoteM3CaptureCard(checked = false),
        remoteM3CaptureCard(bound = true),
        remoteM3SeededCard(),
      )
      .forEach { assertTrue(compile(it).isNotEmpty()) }
  }
}
