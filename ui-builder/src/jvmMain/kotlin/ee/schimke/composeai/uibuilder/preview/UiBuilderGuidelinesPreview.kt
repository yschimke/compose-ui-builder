package ee.schimke.composeai.uibuilder.preview

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import ee.schimke.composeai.uibuilder.editor.GuidelinesSection
import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import ee.schimke.composeai.uibuilder.guidelines.DesignGuidelineController
import ee.schimke.composeai.uibuilder.guidelines.DesignGuidelineHost
import ee.schimke.composeai.uibuilder.guidelines.DesignGuidelinePrompt
import ee.schimke.composeai.uibuilder.guidelines.DesignGuidelineRecord
import kotlinx.serialization.json.Json

@Preview(widthDp = 360, heightDp = 520)
@Composable
fun UiBuilderGuidelinesAgentPreview() {
  val controller = remember {
    DesignGuidelineController(
      object : DesignGuidelineHost {
        override suspend fun sharedResult() =
          DesignGuidelineRecord(
            revision = 1,
            model = "claude-sonnet-4-6",
            rulesVersion = 6,
            asked = listOf("mobile.navigation.rail-on-expanded"),
            verdicts =
              DesignGuidelinePrompt.parseVerdicts(
                """{"verdicts":[{"ruleId":"mobile.navigation.rail-on-expanded","verdict":"fail",""" +
                  """"confidence":0.9,"nodeIds":["nav"],"reason":"Use a navigation rail on expanded widths."}]}""",
              ),
            ranBy = "agent:claude-code",
          )
      },
    )
  }
  Surface(color = MaterialTheme.colorScheme.surface) {
    Column(Modifier.padding(16.dp)) {
      GuidelinesSection(controller, previewGuidelineDocument(), {}, {})
    }
  }
}

@Preview(widthDp = 360, heightDp = 520)
@Composable
fun UiBuilderGuidelinesServerPreview() {
  val controller = remember {
    DesignGuidelineController(
      object : DesignGuidelineHost {
        override suspend fun serverAccess() =
          DesignGuidelineHost.ServerCheckAccess(
            serverCheck = true,
            model = "deepseek/deepseek-v4.1-flash",
            reason = null,
          )
      },
    )
  }
  Surface(color = MaterialTheme.colorScheme.surface) {
    Column(Modifier.padding(16.dp)) {
      GuidelinesSection(controller, previewGuidelineDocument(), {}, {})
    }
  }
}

private fun previewGuidelineDocument(): UiBuilderDocument =
  Json.decodeFromString(
    UiBuilderDocument.serializer(),
    """
    {
      "schema": "compose-ui-builder-document/v1-candidate",
      "id": "inbox", "title": "Inbox", "revision": 1,
      "catalogPin": {"systemId": "m3"},
      "environment": {"widthDp": 412, "heightDp": 915},
      "stateVariables": {},
      "roots": ["nav"],
      "nodes": {"nav": {"id": "nav", "componentId": "m3/button"}}
    }
    """,
  )
