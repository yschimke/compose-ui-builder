package ee.schimke.composeai.uibuilder.export

import de.infix.testBalloon.framework.core.testSuite
import java.io.File
import kotlin.test.*
import kotlinx.serialization.json.JsonPrimitive

/** The player proof reads exact output from the shared production exporter. */
val RemoteDocumentJsonPlayerFixturesTest by testSuite {
  test("write mutable string JSON for the real player proof") {
    val output = File("build/remote-json-strings").apply { mkdirs() }
    listOf("Ready", "Changed", "@second", "$" + "second", "", "Résumé 👋").forEachIndexed {
      index,
      value ->
      val result =
        assertIs<RemoteDocumentJsonExporter.Result.Emitted>(
          RemoteDocumentJsonExporter.export(remoteJsonStringFixture(value)),
        )
      File(output, "$index.json").writeText(result.source)
      File(output, "$index.expected.txt").writeText(value)
    }
  }

  test("write production JSON for the real player proof") {
    val scenarios =
      mapOf(
        "Integer" to listOf(JsonPrimitive(10), JsonPrimitive(20)),
        "AdjacentInteger" to listOf(JsonPrimitive(16777216), JsonPrimitive(16777217)),
        "Extremes" to listOf(JsonPrimitive(Int.MIN_VALUE), JsonPrimitive(Int.MAX_VALUE)),
        "Boolean" to listOf(JsonPrimitive(false), JsonPrimitive(true)),
        "ManyCases" to (10..130 step 10).map(::JsonPrimitive),
        "Float" to listOf(JsonPrimitive(1.25f), JsonPrimitive(2.5f)),
        "FloatAdjacent" to
          listOf(JsonPrimitive(1f), JsonPrimitive(Float.fromBits(1f.toBits() + 1))),
        "FloatSubnormal" to
          listOf(JsonPrimitive(Float.MIN_VALUE), JsonPrimitive(Float.MIN_VALUE * 2)),
        "FloatExtremes" to listOf(JsonPrimitive(-Float.MAX_VALUE), JsonPrimitive(Float.MAX_VALUE)),
      )
    val output = File("build/remote-json-selection").apply { mkdirs() }
    scenarios.forEach { (name, values) ->
      for (density in listOf(1, 2)) {
        val result =
          assertIs<RemoteDocumentJsonExporter.Result.Emitted>(
            RemoteDocumentJsonExporter.export(remoteJsonSelectionFixture(values, density)),
          )
        File(output, "$name-$density.json").writeText(result.source)
      }
    }
  }

  test("write recipe JSON for the real player proof") {
    val output = File("build/remote-json-recipes").apply { mkdirs() }
    val documents =
      mapOf(
        "capture-card" to remoteM3CaptureCard(),
        "capture-card-off" to remoteM3CaptureCard(checked = false),
        "capture-card-bound" to remoteM3CaptureCard(bound = true),
        "seeded-card" to remoteM3SeededCard(),
      )
    documents.forEach { (name, document) ->
      val result = RemoteDocumentJsonExporter.export(document, remoteJsonRecipesFixture)
      assertIs<RemoteDocumentJsonExporter.Result.Emitted>(result, "$name: $result")
      File(output, "$name.json").writeText(result.source)
    }
  }
}
