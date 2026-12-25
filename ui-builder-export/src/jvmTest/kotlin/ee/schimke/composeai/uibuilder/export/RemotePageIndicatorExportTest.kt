package ee.schimke.composeai.uibuilder.export

import de.infix.testBalloon.framework.core.testSuite
import kotlin.test.assertContains
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * A page indicator's `RemotePageIndicatorState` is built from its two properties, so the dots can
 * follow a design's Int state.
 */
val RemotePageIndicatorExportTest by testSuite {
  test("a selected page read from state follows it") {
    val source =
      assertIs<WearWidgetCodeExporter.Result.Emitted>(
          export("""{"type":"state","variable":"page"}"""),
        )
        .source

    assertContains(source, "RemoteHorizontalPageIndicator(")
    assertContains(source, "rememberRemotePageIndicatorState(pageCount = 5, selectedPage = page)")
    assertContains(source, "selectedColor = RemoteMaterialTheme.colorScheme.primary")
    // alpha13's indicator takes it, and the canvas draws it: the export keeps what the author set.
    assertContains(source, "backgroundColor = Color(0x80000000).rc")
    assertContains(source, "val page = remember { MutableRemoteInt(1) }")
    assertContains(
      source,
      "import androidx.wear.compose.remote.material3.rememberRemotePageIndicatorState",
    )
  }

  test("a literal selected page is an Int literal") {
    val source =
      assertIs<WearWidgetCodeExporter.Result.Emitted>(export("""{"type":"int","value":2}""")).source

    assertContains(source, "selectedPage = 2.ri")
    assertTrue("import androidx.compose.remote.creation.compose.state.ri" in source, source)
  }
}

private fun export(selectedPage: String): WearWidgetCodeExporter.Result =
  WearWidgetCodeExporter.export(
    Json.decodeFromJsonElement<UiBuilderDocument>(
      Json.parseToJsonElement(
        """
          {"schema":"ui-builder-design-v1","id":"pages","title":"Pages","revision":1,
           "catalogPin":{},"environment":{},
           "stateVariables":{"page":{"type":"value","valueType":"int","initialValue":1,
             "nullable":false,"persistence":"session"}},
           "roots":["host"],
           "nodes":{
            "host":{"id":"host","componentId":"remote-m3/widget-container-small",
              "slots":{"content":["dots"]}},
            "dots":{"id":"dots","componentId":"$REMOTE_HORIZONTAL_PAGE_INDICATOR_ID",
              "properties":{"pageCount":{"type":"int","value":5},"selectedPage":$selectedPage,
                "selectedColor":{"type":"colorToken","value":"primary"},
                "backgroundColor":{"type":"color","value":"#80000000"}}}}}
          """,
      ) as JsonObject,
    ),
  )
