package ee.schimke.composeai.uibuilder

import de.infix.testBalloon.framework.core.testSuite
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The remote-m3 palette offers each progress indicator's `progress`, from the record's determinate
 * call. A design that could not set it drew a ring by hand instead.
 */
val RemoteProgressIndicatorCatalogTest by testSuite {
  testSuite("every remote progress indicator offers progress") {
    for (id in
      listOf(
        "remote-m3/remote-circular-progress-indicator",
        "remote-m3/remote-linear-progress-indicator",
        "remote-m3/remote-curved-progress-indicator",
      )) {
      test(id) {
        val component = assertNotNull(catalog.componentsById[id], "$id is not on the palette")
        val names = component.properties.map { it.name }
        assertTrue("progress" in names, "$id offers $names")
      }
    }
  }

  test("the circular indicator keeps its record's angles") {
    val names =
      catalog.componentsById
        .getValue("remote-m3/remote-circular-progress-indicator")
        .properties
        .map { it.name }

    assertTrue("startAngle" in names && "endAngle" in names, names.toString())
  }
}

private val catalog = publishedTestCatalog("remote-m3")
