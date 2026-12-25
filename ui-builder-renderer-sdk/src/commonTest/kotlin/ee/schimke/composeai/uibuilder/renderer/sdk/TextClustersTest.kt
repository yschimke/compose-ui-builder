package ee.schimke.composeai.uibuilder.renderer.sdk

import de.infix.testBalloon.framework.core.testSuite
import kotlin.test.assertEquals

/** Curved text places one reader-visible character at a time, never half of one. */
val TextClustersTest by testSuite {
  test("plain text splits per character") {
    assertEquals(listOf("1", "2", ":", "3", "0"), clusters("12:30"))
  }

  test("surrogate pairs, marks and emoji sequences stay whole") {
    val thumbsUpDark = "👍🏿"
    val family = "👩‍👧"
    val flag = "🇬🇧"
    val heart = "❤️"
    val accented = "é"

    assertEquals(
      listOf("a", thumbsUpDark, family, flag, flag, heart, accented, "b"),
      clusters("a$thumbsUpDark$family$flag$flag$heart${accented}b"),
    )
  }
}
