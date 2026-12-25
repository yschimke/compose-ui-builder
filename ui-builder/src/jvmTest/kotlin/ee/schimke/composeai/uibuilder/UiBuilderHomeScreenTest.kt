@file:OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)

package ee.schimke.composeai.uibuilder

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.renderComposeScene
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.Density
import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.capability.CapabilityCatalogParser
import ee.schimke.composeai.uibuilder.editor.EditorColors
import ee.schimke.composeai.uibuilder.editor.EditorNoticeAction
import ee.schimke.composeai.uibuilder.editor.ExistingDesignsPanel
import ee.schimke.composeai.uibuilder.editor.ProvideUiBuilderBrand
import ee.schimke.composeai.uibuilder.editor.UiBuilderHomeDesign
import ee.schimke.composeai.uibuilder.editor.UiBuilderNewDesignCatalog
import ee.schimke.composeai.uibuilder.editor.UiBuilderNewDesignScreen
import ee.schimke.composeai.uibuilder.editor.UiBuilderNewDesignTemplate
import ee.schimke.composeai.uibuilder.editor.UiBuilderReleaseNote
import ee.schimke.composeai.uibuilder.editor.canvasFrameDp
import ee.schimke.composeai.uibuilder.editor.homeDesignFolders
import ee.schimke.composeai.uibuilder.editor.newDesignDefaultTitle
import ee.schimke.composeai.uibuilder.editor.withTemplatePreviews
import ee.schimke.composeai.uibuilder.export.NEW_DESIGN_ID
import ee.schimke.composeai.uibuilder.export.UiBuilderCatalogPlatform
import ee.schimke.composeai.uibuilder.export.WearWidgetHostShape
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image

/**
 * The builder's home page, drawn at `/ui-builder/` when no design is named: besides New design, a
 * person can open an existing design or start a new one from it; the panel offering those is absent
 * (not empty) where the host can't.
 */
val UiBuilderHomeScreenTest by testSuite {
  test("the home screen lists what is already here and offers both beginnings") {
    runComposeUiTest {
      setContent {
        UiBuilderNewDesignScreen(
          catalogs = catalogs,
          initialCatalogSystemId = "m3-catalog",
          designs = designs,
          onOpenDesign = {},
          onCopyDesign = {},
          onBrowseDesigns = {},
          onCreate = { _, _, _, _, _ -> },
        )
      }

      onNodeWithText("New design").assertIsDisplayed()
      onNodeWithText("Mobile app").assertIsDisplayed()
      onNodeWithText("Available kinds").assertDoesNotExist()
      onNodeWithText("Catalog").assertDoesNotExist()
      onNodeWithText("Adaptive app").assertDoesNotExist()
      onNodeWithText("List-detail screen").assertDoesNotExist()
      onNodeWithText("Recent designs").assertIsDisplayed()
      onNodeWithText("Morning player").assertIsDisplayed()
      onNodeWithText("Mobile app · updated yesterday").assertIsDisplayed()
      onNodeWithContentDescription("All designs").assertIsDisplayed()
    }
  }

  /**
   * A preview passes a fixed name so its render is stable; the app passes none and generates one.
   */
  /**
   * The title is a second, separate field (yschimke/compose-ui-builder#67): what a person types is
   * the design's name everywhere it is shown, and an empty one becomes the id in words rather than
   * the template's generic "Untitled …", so two blank designs can be told apart.
   */
  test("the form creates with the typed title, or the id in words when it is left empty") {
    runComposeUiTest {
      val created = mutableListOf<Pair<String, String>>()
      setContent {
        UiBuilderNewDesignScreen(
          catalogs = catalogs,
          initialCatalogSystemId = "m3-catalog",
          initialDesignId = "sunny-otter",
          onCreate = { _, designId, _, _, title -> created += designId to title },
        )
      }
      onNodeWithContentDescription("Design title").performScrollTo().assertIsDisplayed()
      onNodeWithText("Sunny otter").assertExists()
      onNodeWithText("Create").performScrollTo().performClick()

      onNodeWithContentDescription("Design title").performTextReplacement("  Checkout flow ")
      onNodeWithText("Create").performScrollTo().performClick()

      assertEquals(
        listOf("sunny-otter" to "Sunny otter", "sunny-otter" to "Checkout flow"),
        created,
      )
    }
  }

  test("a default title reads the id as words") {
    assertEquals("Sunny otter", newDesignDefaultTitle("sunny-otter"))
    assertEquals("Checkout v2 final", newDesignDefaultTitle("checkout_v2.final"))
    assertEquals("Untitled design", newDesignDefaultTitle(""))
  }

  test("a given design name is pre-filled, and the app's default is a generated one") {
    runComposeUiTest {
      var initial by mutableStateOf<String?>("sunny-otter")
      var createdId: String? = null
      setContent {
        key(initial) {
          UiBuilderNewDesignScreen(
            catalogs = catalogs,
            initialCatalogSystemId = "m3-catalog",
            initialDesignId = initial,
            onCreate = { _, designId, _, _, _ -> createdId = designId },
          )
        }
      }
      onNodeWithContentDescription("More options").performScrollTo().performClick()
      onNodeWithContentDescription("Design ID").assertTextContains("sunny-otter")
      onNodeWithText("Create").performScrollTo().performClick()
      assertEquals("sunny-otter", createdId)

      initial = null
      waitForIdle()
      onNodeWithText("Create").performScrollTo().performClick()
      val generated = assertNotNull(createdId)
      assertNotEquals("sunny-otter", generated)
      assertTrue(generated.isNotBlank())
    }
  }

  test("the id, visibility and state wait behind More options") {
    runComposeUiTest {
      var created: String? = null
      setContent {
        UiBuilderNewDesignScreen(
          catalogs = catalogs,
          initialCatalogSystemId = "m3-catalog",
          initialDesignId = "quiet-heron",
          onCreatePublic = { _, _, _, _, _ -> },
          onCreate = { _, designId, _, _, _ -> created = designId },
        )
      }
      onNodeWithContentDescription("Design title").assertExists()
      onNodeWithContentDescription("Design ID").assertDoesNotExist()
      onNodeWithText("Public (read only)").assertDoesNotExist()
      onNodeWithContentDescription("Add state variables").assertDoesNotExist()
      // Folded away, the defaults still create the design.
      onNodeWithText("Create").performScrollTo().performClick()
      assertEquals("quiet-heron", created)
      onNodeWithContentDescription("More options").performScrollTo().performClick()
      onNodeWithContentDescription("Design ID").assertTextContains("quiet-heron")
      onNodeWithText("Public (read only)").assertExists()
      onNodeWithContentDescription("Add state variables").assertExists()
    }
  }

  test("opening and copying name the design they were pressed on") {
    runComposeUiTest {
      var opened: String? = null
      var copied: String? = null
      setContent {
        UiBuilderNewDesignScreen(
          catalogs = catalogs,
          initialCatalogSystemId = "m3-catalog",
          designs = designs,
          onOpenDesign = { opened = it },
          onCopyDesign = { copied = it },
          onBrowseDesigns = {},
          onCreate = { _, _, _, _, _ -> },
        )
      }

      onNodeWithContentDescription("Open morning-player").performClick()
      assertEquals("morning-player", opened)
      assertNull(copied)

      onNodeWithContentDescription("Start from morning-player").performClick()
      assertEquals("morning-player", copied)
    }
  }

  test("a design starts unfiled and can be moved into a new folder") {
    runComposeUiTest {
      var moved: Pair<String, String?>? = null
      setContent {
        UiBuilderNewDesignScreen(
          catalogs = catalogs,
          initialCatalogSystemId = "m3-catalog",
          designs = designs,
          onMoveDesign = { designId, folder -> moved = designId to folder },
          onCreate = { _, _, _, _, _ -> },
        )
      }

      onNodeWithText("Folder ·").assertDoesNotExist()
      onNodeWithContentDescription("More actions for morning-player").performClick()
      onNodeWithContentDescription("New folder").performTextInput("Music")
      onNodeWithText("Create folder and move").performClick()
      assertEquals("morning-player" to "Music", moved)
    }
  }

  test("filed designs are listed under their folder, unfiled last") {
    runComposeUiTest {
      val filed =
        listOf(
          UiBuilderHomeDesign("loose-sketch", "Loose sketch", "m3-catalog"),
          UiBuilderHomeDesign("watch-face", "Watch face", "m3-catalog", folder = "wear"),
          UiBuilderHomeDesign("tile-draft", "Tile draft", "m3-catalog", folder = "Tiles"),
        )
      setContent {
        UiBuilderNewDesignScreen(
          catalogs = catalogs,
          initialCatalogSystemId = "m3-catalog",
          designs = filed,
          onOpenDesign = {},
          onCreate = { _, _, _, _, _ -> },
        )
      }

      val headings =
        onAllNodes(isHeading()).fetchSemanticsNodes().map {
          it.config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString()
        }
      assertEquals(listOf("Tiles", "wear", "No folder"), headings.filter { it in FOLDER_HEADINGS })
      // The heading says the folder, so the row no longer repeats it.
      onNodeWithText("Folder · wear").assertDoesNotExist()
      assertEquals(
        listOf("tile-draft", "watch-face", "loose-sketch"),
        homeDesignFolders(filed).flatMap { (_, group) -> group.map { it.designId } },
      )
    }
  }

  test("nothing filed stays one list with no folder headings") {
    runComposeUiTest {
      setContent {
        UiBuilderNewDesignScreen(
          catalogs = catalogs,
          initialCatalogSystemId = "m3-catalog",
          designs = designs,
          onOpenDesign = {},
          onCreate = { _, _, _, _, _ -> },
        )
      }

      onNodeWithText("No folder").assertDoesNotExist()
    }
  }

  /**
   * Creating still works and submits what was asked; the form is shared with the editor's dialog.
   */
  test("creating reports the catalog, the template and the generated id") {
    runComposeUiTest {
      var created: List<String>? = null
      setContent {
        UiBuilderNewDesignScreen(
          catalogs = catalogs,
          initialCatalogSystemId = "m3-catalog",
          onCreate = { catalog, designId, template, _, _ ->
            created = listOf(catalog, designId, template)
          },
        )
      }

      onNodeWithContentDescription("Create design").performScrollTo().performClick()
      val submitted = checkNotNull(created)
      assertEquals("m3-catalog", submitted[0])
      assertEquals("blank", submitted[2])
      // Whatever was rolled, it is a valid id — which is what makes the button pressable at all.
      assertEquals(true, NEW_DESIGN_ID.matches(submitted[1]), submitted[1])
    }
  }

  /** A host with no index and nothing to copy shows the create panel alone, as it always did. */
  test("the chosen starting point is submitted and release notes remain available") {
    runComposeUiTest {
      val submitted = mutableListOf<String>()
      setContent {
        UiBuilderNewDesignScreen(
          catalogs =
            listOf(
              UiBuilderNewDesignCatalog(
                "m3-catalog",
                "Mobile app",
                listOf(
                  UiBuilderNewDesignTemplate("blank", "Blank screen", ""),
                  UiBuilderNewDesignTemplate("hello", "Hello sample", ""),
                ),
              ),
            ),
          initialCatalogSystemId = "m3-catalog",
          releaseNotes = listOf(UiBuilderReleaseNote("9.9.0", "2026-09-25", listOf("a new thing"))),
          onCreate = { catalog, _, template, _, _ -> submitted += "$catalog/$template" },
        )
      }
      onNodeWithText("What's new").performScrollTo().assertIsDisplayed()
      onNodeWithText("• A new thing").performScrollTo().assertIsDisplayed()
      onNodeWithText("Hello sample").performScrollTo().performClick()
      onNodeWithContentDescription("Create design").performScrollTo().performClick()
      onNodeWithText("Blank screen").performScrollTo().performClick()
      onNodeWithContentDescription("Create design").performScrollTo().performClick()
      assertEquals(listOf("m3-catalog/hello", "m3-catalog/blank"), submitted)
    }
  }

  test("across devices the form asks for the device, then the kind") {
    runComposeUiTest {
      var created: Pair<String, String>? = null
      fun catalog(id: String, label: String, platform: UiBuilderCatalogPlatform, template: String) =
        UiBuilderNewDesignCatalog(
          id,
          label,
          listOf(
            UiBuilderNewDesignTemplate(template, template.replaceFirstChar(Char::uppercase), ""),
          ),
          platform = platform,
        )
      setContent {
        UiBuilderNewDesignScreen(
          catalogs =
            listOf(
              catalog("m3-catalog", "Mobile app", UiBuilderCatalogPlatform.MOBILE, "phone-blank"),
              catalog("wear-m3", "Wear app", UiBuilderCatalogPlatform.WEAR, "watch-blank"),
              catalog("remote-m3", "Wear widget", UiBuilderCatalogPlatform.REMOTE_COMPOSE, "tile"),
              catalog(
                "remote-widgets",
                "Launcher widget",
                UiBuilderCatalogPlatform.REMOTE_COMPOSE,
                "launcher",
              ),
              catalog("xr", "Glasses", UiBuilderCatalogPlatform.MOBILE, "glance"),
            ),
          initialCatalogSystemId = "m3-catalog",
          onCreate = { catalog, _, template, _, _ -> created = catalog to template },
        )
      }
      listOf("Phone & tablet", "Watch", "Widget", "Glasses").forEach {
        onNodeWithText(it).assertIsDisplayed()
      }
      // Nothing is folded away, and one catalog per device needs no second question.
      onNodeWithText("Other design types…").assertDoesNotExist()
      onNodeWithText("Which kind?").assertDoesNotExist()
      onNodeWithText("Phone-blank").assertIsDisplayed()

      onNodeWithText("Widget").performClick()
      onNodeWithText("Which kind?").assertIsDisplayed()
      onNodeWithText("Wear widget").assertIsSelected()
      onNodeWithText("Launcher widget").performClick()
      onNodeWithText("Launcher").assertIsDisplayed()
      onNodeWithText("Tile").assertDoesNotExist()
      onNodeWithContentDescription("Create design").performScrollTo().performClick()
      assertEquals("remote-widgets" to "launcher", created)

      onNodeWithText("Glasses").performClick()
      onNodeWithText("Which kind?").assertDoesNotExist()
      onNodeWithContentDescription("Create design").performScrollTo().performClick()
      assertEquals("xr" to "glance", created)
    }
  }

  test("switching design types shows only their templates and resets the selection") {
    runDesktopComposeUiTest(width = 400, height = 900) {
      var created: Pair<String, String>? = null
      val types =
        listOf(
            UiBuilderNewDesignCatalog(
              "m3-catalog",
              "Mobile app",
              listOf(
                UiBuilderNewDesignTemplate("blank", "Blank screen", "Empty phone screen"),
                UiBuilderNewDesignTemplate("hello", "Hello sample", "Phone starter"),
              ),
            ),
            UiBuilderNewDesignCatalog(
              "wear-m3",
              "Wear app",
              listOf(
                UiBuilderNewDesignTemplate("wear-screen", "Blank screen", "Empty watch screen"),
                UiBuilderNewDesignTemplate("wear-list", "Activity list", "Watch starter"),
              ),
            ),
            UiBuilderNewDesignCatalog(
              "remote-m3",
              "Remote Compose",
              listOf(
                UiBuilderNewDesignTemplate(
                  "wear-widget-small",
                  "Blank small widget",
                  "Empty widget",
                ),
                UiBuilderNewDesignTemplate("weather-widget", "Weather", "Widget starter"),
              ),
            ),
            UiBuilderNewDesignCatalog(
              "a2ui",
              "A2UI surface",
              listOf(UiBuilderNewDesignTemplate("column", "Column", "A2UI starter")),
            ),
          )
          .map { choice ->
            if (choice.systemId == "a2ui") choice
            else
              choice
                .copy(primary = true)
                .withTemplatePreviews(
                  CapabilityCatalogParser.parse(
                    resource("/${choice.systemId}-capabilities-v1.json"),
                  ),
                  publishedTestTemplates(choice.systemId),
                )
          }
      setContent {
        UiBuilderNewDesignScreen(
          catalogs = types,
          initialDesignId = "sunny-otter",
          initialCatalogSystemId = "m3-catalog",
          onCreate = { catalog, _, template, _, _ -> created = catalog to template },
        )
      }
      fun capture(name: String) {
        onNodeWithText("UI Builder").performScrollTo()
        val folder =
          File(System.getProperty("uiBuilderProjectDir"), "build/new-design-evidence").apply {
            mkdirs()
          }
        File(folder, "$name.png")
          .writeBytes(
            requireNotNull(
                Image.makeFromBitmap(onRoot().captureToImage().asSkiaBitmap())
                  .encodeToData(EncodedImageFormat.PNG),
              )
              .bytes,
          )
      }
      capture("mobile-app")
      onNodeWithTag("template-preview-hello", useUnmergedTree = true).performClick()
      onNodeWithContentDescription("Create design").performScrollTo().performClick()
      assertEquals("m3-catalog" to "hello", created)
      onNodeWithText("Wear app").performScrollTo().performClick()
      onNodeWithText("Hello sample").assertDoesNotExist()
      onNodeWithText("Activity list").assertIsDisplayed()
      capture("wear-app")
      onNodeWithContentDescription("Create design").performScrollTo().performClick()
      assertEquals("wear-m3" to "wear-screen", created)
      onNodeWithText("Activity list").performScrollTo().performClick()
      onNodeWithContentDescription("Create design").performScrollTo().performClick()
      assertEquals("wear-m3" to "wear-list", created)
      onNodeWithText("Remote Compose").performScrollTo().performClick()
      onNodeWithText("Activity list").assertDoesNotExist()
      capture("wear-widget")
      onNodeWithText("Weather").performScrollTo().performClick()
      onNodeWithContentDescription("Create design").performScrollTo().performClick()
      assertEquals("remote-m3" to "weather-widget", created)
      onNodeWithText("Mobile app").performScrollTo().performClick()
      onNodeWithContentDescription("Create design").performScrollTo().performClick()
      assertEquals("m3-catalog" to "blank", created)
      onNodeWithText("A2UI surface").assertDoesNotExist()
      onNodeWithText("Other design types…").performScrollTo().performClick()
      onNodeWithText("A2UI surface").performClick()
      onNodeWithText("Column").assertIsDisplayed()
      onNodeWithContentDescription("Create design").performScrollTo().performClick()
      assertEquals("a2ui" to "column", created)
      onNodeWithText("Hide other design types").performScrollTo().performClick()
      onNodeWithText("A2UI surface").assertDoesNotExist()
      onNodeWithText("Column").performScrollTo().assertIsDisplayed()
      onNodeWithText("Other design types…").performScrollTo().performClick()
      onNodeWithText("A2UI surface").assertIsSelected()
    }
  }

  test("the designs panel is absent where the host offers neither") {
    runComposeUiTest {
      setContent {
        UiBuilderNewDesignScreen(
          catalogs = catalogs,
          initialCatalogSystemId = "m3-catalog",
          onCreate = { _, _, _, _, _ -> },
        )
      }

      onNodeWithText("New design").assertIsDisplayed()
      onNodeWithText("Recent designs").assertDoesNotExist()
    }
  }

  test("recent designs lead with large previews and retain open duplicate and folder actions") {
    runDesktopComposeUiTest(width = 1000, height = 900) {
      val fixture =
        Json.parseToJsonElement(resource("/jetcaster-discover-operations-v1.json")).jsonObject
      val samples = listOf("wear-m3" to "wear-list", "remote-m3" to "weather-widget")
      val images = samples.associate { (catalog, template) ->
        val document =
          publishedTestSeed(
            systemId = catalog,
            templateId = template,
            designId = template,
            catalogRevision = "candidate",
            nativeRuntimeId = "candidate",
          )
        val normalized =
          document.copy(
            environment = JsonObject(document.environment + ("density" to JsonPrimitive(1))),
          )
        val (width, height) = document.canvasFrameDp(WearWidgetHostShape.Default)
        template to
          renderComposeScene(width.toInt(), height.toInt(), Density(1f)) {
              ProductionUiBuilderSurface(normalized)
            }
            .toComposeImageBitmap()
      }
      val recent =
        listOf(
          UiBuilderHomeDesign(
            "wear-list",
            "Activity",
            "wear-m3",
            folder = "Watch",
            updatedLabel = "updated today",
            revision = 7,
          ),
          UiBuilderHomeDesign(
            "weather-widget",
            "Weather",
            "remote-m3",
            folder = "Watch",
            updatedLabel = "updated yesterday",
            revision = 3,
          ),
        )
      val requested = mutableListOf<Pair<String, Long>>()
      var opened: String? = null
      var copied: String? = null
      setContent {
        MaterialTheme(colorScheme = EditorColors) {
          ExistingDesignsPanel(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            designs = recent,
            onOpenDesign = { opened = it },
            onCopyDesign = { copied = it },
            onBrowseDesigns = {},
            onMoveDesign = { _, _ -> },
            loadThumbnail = { id, revision ->
              requested += id to revision
              images[id]
            },
          )
        }
      }
      waitForIdle()
      assertEquals(setOf("wear-list" to 7L, "weather-widget" to 3L), requested.toSet())
      val preview =
        onNodeWithContentDescription("Preview of Activity").fetchSemanticsNode().boundsInRoot
      assertTrue(
        preview.width > 300f && preview.height >= 180f,
        "Preview should dominate its card: $preview",
      )
      onNodeWithContentDescription("Preview of Activity").performClick()
      assertEquals("wear-list", opened)
      onNodeWithContentDescription("Start from weather-widget").performClick()
      assertEquals("weather-widget", copied)
      val folder =
        File(System.getProperty("uiBuilderProjectDir"), "build/new-design-evidence").apply {
          mkdirs()
        }
      File(folder, "recent-designs.png")
        .writeBytes(
          requireNotNull(
              Image.makeFromBitmap(onRoot().captureToImage().asSkiaBitmap())
                .encodeToData(EncodedImageFormat.PNG),
            )
            .bytes,
        )
      onNodeWithContentDescription("More actions for wear-list").performClick()
      onNodeWithText("Move to folder").assertIsDisplayed()
    }
  }

  test("a single-catalog host chooses between the catalog's template groups") {
    runDesktopComposeUiTest(width = 520, height = 900) {
      var created: Pair<String, String>? = null
      setContent {
        ProvideUiBuilderBrand(
          UiBuilderBrand(name = "Home Assistant", catalogs = listOf("ha-cards")),
          openHome = {},
        ) {
          UiBuilderNewDesignScreen(
            catalogs = listOf(haCards),
            initialDesignId = "sunny-otter",
            initialCatalogSystemId = "ha-cards",
            releaseNotes = emptyList(),
            onCreate = { catalog, _, template, _, _ -> created = catalog to template },
          )
        }
      }
      onNodeWithText("1. What are you designing?").assertIsDisplayed()
      onNodeWithText("Dashboard card").assertIsSelected()
      onNodeWithText("Tile card").assertIsDisplayed()
      onNodeWithText("Entity widget").assertDoesNotExist()
      captureEvidence("ha-dashboard-card")
      onNodeWithText("Entities card").performScrollTo().performClick()
      onNodeWithContentDescription("Create design").performScrollTo().performClick()
      assertEquals("ha-cards" to "entities", created)
      onNodeWithText("Wear widget").performScrollTo().performClick()
      onNodeWithText("Tile card").assertDoesNotExist()
      onNodeWithText("One entity on a watch widget.").assertIsDisplayed()
      captureEvidence("ha-wear-widget")
      onNodeWithContentDescription("Create design").performScrollTo().performClick()
      assertEquals("ha-cards" to "wear-entity", created)
      onNodeWithText("Launcher widget").performScrollTo().performClick()
      onNodeWithContentDescription("Create design").performScrollTo().performClick()
      assertEquals("ha-cards" to "launcher-entity", created)
    }
  }

  test("a signed-out visitor to a branded host is asked to sign in instead of creating") {
    runDesktopComposeUiTest(width = 520, height = 700) {
      var signedIn = false
      setContent {
        ProvideUiBuilderBrand(
          UiBuilderBrand(name = "Home Assistant", catalogs = listOf("ha-cards")),
          openHome = {},
        ) {
          UiBuilderNewDesignScreen(
            catalogs = listOf(haCards),
            initialDesignId = "sunny-otter",
            initialCatalogSystemId = "ha-cards",
            releaseNotes = emptyList(),
            signInToCreate = EditorNoticeAction("Sign in with GitHub") { signedIn = true },
            onCreate = { _, _, _, _, _ -> error("a signed-out visitor cannot create") },
          )
        }
      }
      onNodeWithText("New design").assertIsDisplayed()
      onNodeWithText("1. What are you designing?").assertDoesNotExist()
      onNodeWithContentDescription("Create design").assertDoesNotExist()
      captureEvidence("ha-sign-in-to-create")
      onNodeWithText("Sign in with GitHub").performClick()
      assertTrue(signedIn)
    }
  }

  test("a brand that narrows the catalogs offers each of them in the row") {
    runDesktopComposeUiTest(width = 520, height = 900) {
      val tiles =
        UiBuilderNewDesignCatalog(
          systemId = "ha-tiles",
          label = "Wall tablet",
          description = "Full-screen kiosk panels",
          templates = listOf(UiBuilderNewDesignTemplate("panel", "Panel", "A blank panel.")),
        )
      setContent {
        ProvideUiBuilderBrand(
          UiBuilderBrand(name = "Home Assistant", catalogs = listOf("ha-cards", "ha-tiles")),
          openHome = {},
        ) {
          UiBuilderNewDesignScreen(
            catalogs = listOf(haCards, tiles),
            initialDesignId = "sunny-otter",
            initialCatalogSystemId = "ha-cards",
            releaseNotes = emptyList(),
            onCreate = { _, _, _, _, _ -> },
          )
        }
      }
      // The app bar and the catalog's own card both say it.
      onAllNodesWithText("Home Assistant").assertCountEquals(2)
      onNodeWithText("Dashboard cards and widgets").assertIsDisplayed()
      // Not promoted, but the host chose to offer it: in the row, not behind "Other design types".
      onNodeWithText("Wall tablet").assertIsDisplayed()
      onNodeWithText("Other design types…").assertDoesNotExist()
      // Beside another catalog, the groups head sections of the starting points again.
      onNodeWithText("Dashboard card").performScrollTo().assertIsDisplayed()
      captureEvidence("ha-two-catalogs")
      onNodeWithText("Wall tablet").performClick()
      onNodeWithText("Panel").assertIsDisplayed()
    }
  }
}

private val catalogs =
  listOf(
    UiBuilderNewDesignCatalog(
      systemId = "m3-catalog",
      label = "Mobile app",
      primary = true,
      templates = listOf(UiBuilderNewDesignTemplate("blank", "Blank", "An empty scaffold")),
    ),
  )

private val designs =
  listOf(
    UiBuilderHomeDesign(
      designId = "morning-player",
      title = "Morning player",
      catalogSystemId = "m3-catalog",
      updatedLabel = "updated yesterday",
    ),
  )

private val haCards =
  UiBuilderNewDesignCatalog(
    systemId = "ha-cards",
    label = "Home Assistant",
    description = "Dashboard cards and widgets",
    primary = true,
    templates =
      listOf(
        UiBuilderNewDesignTemplate(
          "tile",
          "Tile card",
          "One entity, its icon and state.",
          group = "Dashboard card",
        ),
        UiBuilderNewDesignTemplate(
          "entities",
          "Entities card",
          "A titled list of entities.",
          group = "Dashboard card",
        ),
        UiBuilderNewDesignTemplate(
          "wear-entity",
          "Entity widget",
          "One entity on a watch widget.",
          group = "Wear widget",
        ),
        UiBuilderNewDesignTemplate(
          "launcher-entity",
          "Entity widget",
          "One entity on the home screen.",
          group = "Launcher widget",
        ),
      ),
  )

private fun ComposeUiTest.captureEvidence(name: String) {
  val folder =
    File(System.getProperty("uiBuilderProjectDir"), "build/new-design-evidence").apply {
      mkdirs()
    }
  File(folder, "$name.png")
    .writeBytes(
      requireNotNull(
          Image.makeFromBitmap(onRoot().captureToImage().asSkiaBitmap())
            .encodeToData(EncodedImageFormat.PNG),
        )
        .bytes,
    )
}

private fun resource(path: String): String =
  requireNotNull(object {}.javaClass.getResource(path)).readText()

private val FOLDER_HEADINGS = setOf("Tiles", "wear", "No folder")
