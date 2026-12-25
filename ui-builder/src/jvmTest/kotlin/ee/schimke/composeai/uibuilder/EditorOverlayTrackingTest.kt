package ee.schimke.composeai.uibuilder

import de.infix.testBalloon.framework.core.testSuite
import java.io.File
import kotlin.test.assertEquals

/**
 * Every dialog and menu the editor opens is counted in `EditorOverlays`, by a `TrackEditorOverlay`
 * call just before it. In the browser a catalog runtime's preview is an iframe above the Compose
 * canvas, and it drops beneath only while an overlay is counted: an untracked dialog was drawn
 * under the previews (the Connect agent dialog was).
 */
val EditorOverlayTrackingTest by testSuite {
  test("every editor dialog and menu is tracked as an overlay") {
    val sources =
      File(
        System.getProperty("uiBuilderProjectDir"),
        "src/commonMain/kotlin/ee/schimke/composeai/uibuilder",
      )
    val untracked =
      listOf("editor", "inspector", "reference").flatMap { dir ->
        File(sources, dir)
          .walkTopDown()
          .filter { it.isFile && it.extension == "kt" }
          .flatMap { file ->
            val lines = file.readLines()
            lines.indices
              .filter { i ->
                opener.containsMatchIn(lines[i]) &&
                  lines.subList(maxOf(0, i - 4), i).none { "TrackEditorOverlay(" in it }
              }
              .map { i -> "${file.relativeTo(sources)}:${i + 1}: ${lines[i].trim()}" }
          }
          .toList()
      }
    assertEquals(
      emptyList(),
      untracked,
      "Call TrackEditorOverlay(open) just before each, so catalog previews drop beneath it",
    )
  }
}

private val opener =
  Regex("""^\s*(AlertDialog|BasicAlertDialog|Dialog|DropdownMenu|ModalBottomSheet)\(""")
