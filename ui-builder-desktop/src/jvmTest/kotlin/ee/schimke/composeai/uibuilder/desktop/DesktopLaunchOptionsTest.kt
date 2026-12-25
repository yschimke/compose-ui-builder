package ee.schimke.composeai.uibuilder.desktop

import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.host.OfflineCatalog
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

val DesktopLaunchOptionsTest by testSuite {
  test("no arguments opens the Material 3 workspace offline") {
    val options = DesktopLaunchOptions.parse(emptyArray())

    assertEquals(OfflineCatalog.M3, options.catalog)
    assertNull(options.remoteServer)
  }

  test("the widget catalog is reachable from the command line") {
    val options = DesktopLaunchOptions.parse(arrayOf("--catalog", "remote-m3"))

    assertEquals(OfflineCatalog.REMOTE_M3, options.catalog)
  }

  test("catalog and server combine in either order") {
    val expected = DesktopLaunchOptions("https://preview.coo.ee", OfflineCatalog.WEAR_M3)

    assertEquals(
      expected,
      DesktopLaunchOptions.parse(
        arrayOf("--catalog", "wear-m3", "--server", "https://preview.coo.ee"),
      ),
    )
    assertEquals(
      expected,
      DesktopLaunchOptions.parse(
        arrayOf("--server", "https://preview.coo.ee", "--catalog", "wear-m3"),
      ),
    )
  }

  test("an unknown catalog or flag is refused with the usage") {
    val unknown =
      assertFailsWith<IllegalArgumentException> {
        DesktopLaunchOptions.parse(arrayOf("--catalog", "remote/m3"))
      }
    assertEquals(true, unknown.message?.contains("remote-m3"))
    assertFailsWith<IllegalArgumentException> { DesktopLaunchOptions.parse(arrayOf("--catalog")) }
    assertFailsWith<IllegalArgumentException> {
      DesktopLaunchOptions.parse(arrayOf("--widget", "remote-m3"))
    }
    assertFailsWith<IllegalArgumentException> {
      DesktopLaunchOptions.parse(arrayOf("--catalog", "m3-catalog", "--catalog", "remote-m3"))
    }
  }

  test("each catalog keeps its own workspace and Material 3 keeps the original one") {
    val m3 = designStorePath(OfflineCatalog.M3)

    assertEquals("ui-builder-desktop", m3.fileName.toString())
    assertEquals(m3.resolve("remote-m3"), designStorePath(OfflineCatalog.REMOTE_M3))
    assertNotEquals(
      designStorePath(OfflineCatalog.WEAR_M3),
      designStorePath(OfflineCatalog.REMOTE_M3),
    )
  }

  test("a widget sample opens by its template id") {
    val options =
      DesktopLaunchOptions.parse(arrayOf("--catalog", "remote-m3", "--template", "weather-widget"))

    assertEquals(OfflineCatalog.REMOTE_M3, options.catalog)
    assertEquals("weather-widget", options.template)
  }

  test("a template the catalog does not have is refused with the ones it does") {
    val refused =
      assertFailsWith<IllegalArgumentException> {
        // A widget template asked of the phone catalog, which is the easy mistake to make.
        DesktopLaunchOptions.parse(arrayOf("--template", "weather-widget"))
      }

    assertEquals(true, refused.message?.contains("blank"), refused.message)
  }

  test("a named template keeps a workspace of its own") {
    val widgets = designStorePath(OfflineCatalog.REMOTE_M3)

    assertEquals(
      widgets.resolve("template-weather-widget"),
      designStorePath(OfflineCatalog.REMOTE_M3, template = "weather-widget"),
    )
    assertNotEquals(
      designStorePath(OfflineCatalog.REMOTE_M3, template = "hello-widget"),
      designStorePath(OfflineCatalog.REMOTE_M3, template = "weather-widget"),
    )
  }

  test("a template and a design file are not asked for together") {
    assertFailsWith<IllegalArgumentException> {
      DesktopLaunchOptions.parse(
        arrayOf("--catalog", "remote-m3", "--template", "weather-widget", "a.uid"),
      )
    }
  }

  test("a template is named for people in the menu and the title") {
    assertEquals("Weather widget", templateLabel("weather-widget"))
    assertEquals(
      "Wear widgets Weather widget",
      DesktopDesign.Scratch(OfflineCatalog.REMOTE_M3, "weather-widget").title,
    )
    assertEquals("Wear widgets scratch", DesktopDesign.Scratch(OfflineCatalog.REMOTE_M3).title)
  }

  test("the menu says which templates are blank starting points") {
    assertEquals("Wear screen (blank starter)", templateMenuLabel("wear-screen"))
    assertEquals("Wear widget adaptive (blank starter)", templateMenuLabel("wear-widget-adaptive"))
    assertEquals("Weather widget", templateMenuLabel("weather-widget"))
  }

  test("a catalog file picks its own catalog and must agree with --catalog") {
    val file = java.nio.file.Files.createTempFile("wear", ".json")
    java.nio.file.Files.writeString(
      file,
      OfflineCatalog.WEAR_M3.capabilityJson(),
    )

    val options = DesktopLaunchOptions.parse(arrayOf("--catalog-file", file.toString()))

    assertEquals(OfflineCatalog.WEAR_M3, options.catalog)
    assertEquals("wear-m3", options.catalogOverride?.systemId)
    assertFailsWith<IllegalArgumentException> {
      DesktopLaunchOptions.parse(
        arrayOf("--catalog", "remote-m3", "--catalog-file", file.toString()),
      )
    }
  }
}
