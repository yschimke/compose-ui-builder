package ee.schimke.composeai.uibuilder.export

import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.export.WatchFaceAdaptiveValidation.Severity
import java.io.File
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The adaptive template (watchface-tools' `adaptive-watch-face`: the date, clock and step count
 * rise out of a 150 px bottom strip), broken one way at a time.
 */
val WatchFaceAdaptiveValidationTest by testSuite {
  test("the template's states keep its content clear, with one close fit to warn of") {
    val found = findings(template)
    assertEquals(emptyList(), found.filter { it.severity == Severity.ERROR }, found.toString())
    // The clock's 150 px text box, scaled to 0.75 and raised 60 px, ends 0.7 px above the step
    // count's raised slot: closer than the 8 px content keeps, though the two never touch.
    assertEquals(
      listOf(WatchFaceAdaptiveValidation.OVERLAP to "time"),
      found.map { it.code to it.nodeId },
    )
    assertTrue("0.7 px" in found.single().message, found.single().message)
  }

  test("the Remote Compose watch face format reports the findings as export diagnostics") {
    val catalog =
      Json.parseToJsonElement(File(fixtures, "rc-watchface/ui-builder.json").readText())
        as JsonObject
    val semantics = catalog["statusSemantics"] as JsonObject
    val broken = template.without("steps", "steps-inset")
    val diagnostics = BuiltInCatalogDocumentFormats.ALL.diagnostics(semantics, broken)
    val clearance = diagnostics.single { it.code == WatchFaceAdaptiveValidation.INSET_CLEARANCE }
    assertEquals(
      ee.schimke.composeai.uibuilder.protocol.DiagnosticSeverityV1.ERROR,
      clearance.severity,
    )
    assertEquals("steps", clearance.nodeId)
  }

  test("a face with no layout states has nothing to check") {
    assertEquals(emptyList(), findings(design("rc-watchface", "remote-watch-face")))
  }

  test("content left in the strip is reported at the authored inset") {
    // Without its pose, the step count stays at y 318..388, under the strip (y >= 300).
    val document = template.without("steps", "steps-inset")
    val errors =
      findings(document).filter { it.code == WatchFaceAdaptiveValidation.INSET_CLEARANCE }
    assertEquals(listOf("steps"), errors.map { it.nodeId }, errors.toString())
    assertTrue("150 px bottom strip" in errors.single().message, errors.single().message)
  }

  test("a pose that waits too long leaves content in a smaller strip") {
    // Starting at 0.8, the slot has not moved when the host sends a 100 px strip (p 0.67).
    val document = template.withWatchFaceAdaptiveValidation("steps-inset", "windowStart" to 0.8)
    val errors =
      findings(document).filter { it.code == WatchFaceAdaptiveValidation.INSET_CLEARANCE }
    assertTrue(errors.any { "100 px bottom strip" in it.message }, errors.toString())
  }

  test("text a pose shrinks below 24 px is an error once settled") {
    // 104 px time text at 0.2 is 20.8 px.
    val document = template.withWatchFaceAdaptiveValidation("clock-group-inset", "scale" to 0.2)
    assertTrue(
      (WatchFaceAdaptiveValidation.TEXT_SIZE to "time") in codes(document, Severity.ERROR),
      findings(document).toString(),
    )
  }

  test("a pose that moves content off the round face is an error") {
    val document = template.withWatchFaceAdaptiveValidation("title-group-inset", "y" to -120)
    assertTrue(
      (WatchFaceAdaptiveValidation.SAFE_AREA to "title") in codes(document, Severity.ERROR),
      findings(document).toString(),
    )
  }

  test("content a pose moves into other content overlaps it") {
    // Raised to y 160, the step count lands on the clock's raised text.
    val document = template.withWatchFaceAdaptiveValidation("steps-inset", "y" to 160)
    assertTrue(
      findings(document).any {
        it.code == WatchFaceAdaptiveValidation.OVERLAP &&
          it.severity == Severity.ERROR &&
          "`steps`" in it.message
      },
      findings(document).toString(),
    )
  }

  test("a complication's own text shrinks with its slot") {
    // The step count's 24 px text, in a slot scaled to 0.5, is 12 px.
    val document = template.withWatchFaceAdaptiveValidation("steps-inset", "scale" to 0.5)
    assertTrue(
      (WatchFaceAdaptiveValidation.TEXT_SIZE to "steps-text") in codes(document, Severity.ERROR),
      findings(document).toString(),
    )
  }

  test("text with no stated size is checked at the size the export writes") {
    // The date's part text without a fontSize exports at 32 px: at 0.5 it is 16 px.
    val title = template.nodes.getValue("title")
    val unsized =
      template.copy(
        nodes =
          template.nodes +
            ("title" to title.copy(properties = JsonObject(title.properties - "fontSize"))),
      )
    val document = unsized.withWatchFaceAdaptiveValidation("title-group-inset", "scale" to 0.5)
    assertTrue(
      (WatchFaceAdaptiveValidation.TEXT_SIZE to "title") in codes(document, Severity.ERROR),
      findings(document).toString(),
    )
  }

  test("a pose on a digital clock moves and scales its text") {
    // The clock's own pose (not its group's), as the source export wraps it in a group.
    val pose =
      UiBuilderNode(
        id = "clock-pose",
        componentId = "rc/state-variant",
        properties = JsonObject(mapOf("state" to value("inset.bottom"), "scale" to value(0.2))),
      )
    val clock = template.nodes.getValue("clock")
    val document =
      template.copy(
        nodes =
          template.nodes +
            mapOf(
              "clock-pose" to pose,
              "clock" to clock.copy(slots = clock.slots + ("variants" to listOf("clock-pose"))),
            ),
      )
    assertTrue(
      (WatchFaceAdaptiveValidation.TEXT_SIZE to "time") in codes(document, Severity.ERROR),
      findings(document).toString(),
    )
  }

  test("a pose that moves content into a neighbour still at rest says which to move first") {
    // The step count rises from the start of the inset, the clock only from 60%: the slot reaches
    // the clock's rest box (y 150..300) before the clock makes room.
    val document =
      template.withWatchFaceAdaptiveValidation("clock-group-inset", "windowStart" to 0.6)
    val hint = findings(document).single { it.code == WatchFaceAdaptiveValidation.ORDERING }
    assertEquals(Severity.WARNING, hint.severity)
    assertEquals("clock-group", hint.nodeId)
    assertTrue("make room first: `steps`" in hint.message, hint.message)
    assertTrue("Start `clock-group` earlier or delay `steps`" in hint.message, hint.message)
  }

  test("a card that wholly covers other content overlaps it") {
    // A card over most of the face holds the date and the clock inside it: a collision, however
    // whole the boxes are.
    val document =
      expandable(clockFades = false)
        .withWatchFaceAdaptiveValidation(
          "expandable",
          "cardX" to 40,
          "cardY" to 40,
          "cardWidth" to 370,
          "cardHeight" to 370,
        )
    val overlaps =
      findings(document).filter {
        it.code == WatchFaceAdaptiveValidation.OVERLAP && it.severity == Severity.ERROR
      }
    assertTrue(
      overlaps.any { "`title`" in it.message && "`expandable`" in it.message },
      overlaps.toString(),
    )
  }

  test("text left half faded at a settled pose is a warning") {
    val document = template.withWatchFaceAdaptiveValidation("title-group-inset", "alpha" to 80)
    assertTrue(
      (WatchFaceAdaptiveValidation.HALF_FADED to "title") in codes(document, Severity.WARNING),
      findings(document).toString(),
    )
  }

  test("an inset slower than the system's strip is a warning") {
    val document = template.withWatchFaceAdaptiveValidation("states", "insetDurationMs" to 400)
    val warning = findings(document).single { it.code == WatchFaceAdaptiveValidation.DURATION }
    assertTrue("400 ms" in warning.message, warning.message)
  }

  test("a setting's pose holds the session's back while that setting is edited") {
    // The session's 0.2 leaves the 104 px time at 20.8 px; setting 0's own pose keeps it at 104.
    val found =
      findings(editing(sessionScale = 0.2f, settingScale = 1f)).filter {
        it.code == WatchFaceAdaptiveValidation.TEXT_SIZE && it.nodeId == "time"
      }
    assertEquals(Severity.ERROR, found.single().severity, found.toString())
    val ranges = found.single().ranges
    assertTrue("editing" in ranges, found.toString())
    // In an open session the clock starts small, and setting 0's pose restores it early on.
    val setting = ranges["editing.setting.0"]
    assertTrue(setting == null || setting.endInclusive < 0.2f, found.toString())
  }

  test("a setting is checked in its session and placed on its own lane") {
    val found =
      findings(editing(sessionScale = 1f, settingScale = 0.2f)).filter {
        it.code == WatchFaceAdaptiveValidation.TEXT_SIZE && it.nodeId == "time"
      }
    assertEquals(setOf("editing.setting.0"), found.single().ranges.keys, found.toString())
    val sampled =
      WatchFaceAdaptiveValidation.boxesAt(
        editing(sessionScale = 1f, settingScale = 0.2f),
        mapOf("editing" to 1f, "editing.setting.0" to 1f),
      )
    assertEquals(104f * 0.2f, sampled.getValue("time")[4], 0.01f)
  }

  test("a setting is checked as it moves in an already open session") {
    // The session hides the clock (scale 0, alpha 0); setting 0 shows it at 0.25, 26 px. Rising
    // together they never leave it small and visible, but in an open session the setting's
    // stage 0.6 leaves 104 × 0.15 = 15.6 px at opacity 0.6.
    val document =
      editing(sessionScale = 0f, settingScale = 0.25f)
        .withWatchFaceAdaptiveValidation("clock-editing", "alpha" to 0)
    val found =
      findings(document).filter {
        it.code == WatchFaceAdaptiveValidation.TEXT_SIZE && it.nodeId == "time"
      }
    assertTrue(found.isNotEmpty(), findings(document).toString())
    assertEquals(setOf("editing.setting.0"), found.single().ranges.keys, found.toString())
  }

  test("editing states are not held back by the inset, and an editing face has no slot duration") {
    // In the session, the inset's raise of the clock is held back by the session's own pose.
    val document = editing(sessionScale = 0.9f, settingScale = 0.9f)
    val both =
      WatchFaceAdaptiveValidation.boxesAt(document, mapOf("editing" to 1f, "inset.bottom" to 1f))
    val alone = WatchFaceAdaptiveValidation.boxesAt(document, mapOf("editing" to 1f))
    assertEquals(alone.getValue("time"), both.getValue("time"))
    assertTrue(
      findings(document.withWatchFaceAdaptiveValidation("states", "expandedDurationMs" to 900))
        .none {
          it.code == WatchFaceAdaptiveValidation.DURATION
        },
    )
  }

  test("a card nested in scaled and moved groups is placed innermost first") {
    // outer (scaled to 0.5 about 225, 225 while expanded) > inner (x 50) > the expandable slot.
    val base = expandable(clockFades = true)
    val scene = base.nodes.getValue(base.roots.single())
    val content = scene.slots.getValue("content").map { if (it == "expandable") "outer" else it }
    val document =
      base.copy(
        nodes =
          base.nodes +
            mapOf(
              scene.id to scene.copy(slots = scene.slots + ("content" to content)),
              "outer" to
                group("outer", listOf("inner", "outer-pose"), "width" to 450, "height" to 450),
              "outer-pose" to pose("outer-pose", "complication.0.expanded", "scale" to 0.5),
              "inner" to
                group("inner", listOf("expandable"), "x" to 50, "width" to 450, "height" to 450),
            ),
      )
    val card =
      WatchFaceAdaptiveValidation.boxesAt(document, mapOf("complication.0.expanded" to 1f))
        .getValue("expandable")
    // (60, 140) moves to (110, 140) in the inner group, then to (167.5, 182.5) in the outer one.
    assertEquals(listOf(167.5f, 182.5f, 332.5f, 277.5f), card.take(4))
  }

  test("a group's own scale and angle place its posed content") {
    val inset = mapOf("inset.bottom" to 1f)
    // scaleX 2 about x 0 doubles the date's box and its pose's offset horizontally.
    val stretched =
      wrapped(
        group(
          "outer",
          listOf("title-group"),
          "width" to 450,
          "height" to 450,
          "scaleX" to 2,
          "pivotX" to 0,
        ),
      )
    assertEquals(
      listOf(250f, 48f, 650f, 98f),
      WatchFaceAdaptiveValidation.boxesAt(stretched, inset).getValue("title").take(4),
    )
    // Turned 90 degrees about the face's centre, the 200 × 50 date stands 50 × 200.
    val turned =
      wrapped(group("outer", listOf("title-group"), "width" to 450, "height" to 450, "angle" to 90))
    val box = WatchFaceAdaptiveValidation.boxesAt(turned, emptyMap()).getValue("title")
    assertEquals(50f, box[2] - box[0], 0.01f)
    assertEquals(200f, box[3] - box[1], 0.01f)
  }

  test("a text part's own scale counts toward its size") {
    // 64 px at its own 0.5 is 32 px; its group's pose to 0.5 takes it to 16 px.
    val document =
      template
        .withWatchFaceAdaptiveValidation(
          "title",
          "fontSize" to 64,
          "scaleX" to 0.5,
          "scaleY" to 0.5,
        )
        .withWatchFaceAdaptiveValidation("title-group-inset", "scale" to 0.5)
    assertTrue(
      (WatchFaceAdaptiveValidation.TEXT_SIZE to "title") in codes(document, Severity.ERROR),
      findings(document).toString(),
    )
  }

  test("a clock's own scale counts even when its group holds the pose") {
    // The 104 px time in a clock at its own 0.5 is 52 px; the group's pose to 0.4 takes it to 20.8.
    val document =
      template
        .withWatchFaceAdaptiveValidation("clock", "scaleX" to 0.5, "scaleY" to 0.5)
        .withWatchFaceAdaptiveValidation("clock-group-inset", "scale" to 0.4)
    assertTrue(
      (WatchFaceAdaptiveValidation.TEXT_SIZE to "time") in codes(document, Severity.ERROR),
      findings(document).toString(),
    )
  }

  test("a slot that draws nothing is not checked") {
    // The step count's slot left in the strip, but EMPTY with no layout for it: nothing is drawn.
    val document =
      template
        .without("steps", "steps-inset")
        .without("steps", "steps-complication")
        .withWatchFaceAdaptiveValidation(
          "steps",
          "defaultSystemProviderType" to "EMPTY",
          "supportedTypes" to "EMPTY",
        )
    assertTrue(findings(document).none { it.nodeId == "steps" }, findings(document).toString())
  }

  test("a still node overlapped by two moving ones keeps both overlaps") {
    // The title stays; the clock rises into it, and so does the step count.
    val document =
      template
        .without("title-group", "title-group-inset")
        .withWatchFaceAdaptiveValidation("clock-group-inset", "y" to -100, "scale" to 1)
        .withWatchFaceAdaptiveValidation("steps-inset", "y" to 60)
    val overlaps = findings(document).filter { it.code == WatchFaceAdaptiveValidation.OVERLAP }
    // The title's two overlaps are two findings, each with its own participant and range.
    val participants = overlaps.map { setOf(it.nodeId) + it.related }
    assertTrue(setOf("title", "time") in participants, "$overlaps")
    assertTrue(setOf("title", "steps") in participants, "$overlaps")
  }

  test("a finding says where in the transition it fails") {
    // The date's pose drops it into the strip only late in the move: the clearance fails at the
    // end,
    // and the overlap with the clock (which rises) somewhere along the way.
    val found =
      findings(
        template.withWatchFaceAdaptiveValidation(
          "title-group-inset",
          "y" to 260,
          "windowStart" to 0.5,
        ),
      )
    val sampled = found.filter { "inset.bottom" in it.ranges }
    assertTrue(sampled.isNotEmpty(), found.toString())
    for (finding in sampled) {
      val range = finding.ranges.getValue("inset.bottom")
      assertTrue(range.start > 0f && range.endInclusive <= 1f, "$finding")
    }
  }

  test("nested scales that cancel out leave text at its size") {
    // 32 px text in groups scaled (2, 1) and then (1, 2), under a pose to 0.5: it draws at 32 px.
    fun box(id: String, content: List<String>, vararg values: Pair<String, Any>) =
      group(id, content, "width" to 450, "height" to 450, *values)
    val document =
      wrapped(box("outer", listOf("wide", "outer-pose")))
        .let {
          it.copy(
            nodes =
              it.nodes +
                mapOf(
                  "outer-pose" to pose("outer-pose", "inset.bottom", "scale" to 0.5),
                  "wide" to box("wide", listOf("tall"), "scaleX" to 2),
                  "tall" to box("tall", listOf("title-group"), "scaleY" to 2),
                ),
          )
        }
        .withWatchFaceAdaptiveValidation("title", "fontSize" to 32)
    assertTrue(
      findings(document).none {
        it.code == WatchFaceAdaptiveValidation.TEXT_SIZE && it.nodeId == "title"
      },
      findings(document).toString(),
    )
  }

  test("a card is checked when its compact slot is empty") {
    // The steps slot EMPTY with no layout, but the card it grows into still covers the clock.
    val document =
      expandable(clockFades = false)
        .without("steps", "steps-complication")
        .withWatchFaceAdaptiveValidation(
          "steps",
          "defaultSystemProviderType" to "EMPTY",
          "supportedTypes" to "EMPTY",
        )
    val found = findings(document)
    assertTrue(
      found.any {
        it.code == WatchFaceAdaptiveValidation.OVERLAP &&
          it.severity == Severity.ERROR &&
          "`expandable`" in it.message
      },
      found.toString(),
    )
  }

  test("an invisible compact slot is not checked") {
    // The step count's slot at alpha 0, left in the strip with no pose: nothing is drawn there.
    val document =
      expandable(clockFades = true)
        .without("steps", "steps-inset")
        .withWatchFaceAdaptiveValidation("steps", "alpha" to 0)
    assertTrue(
      findings(document).none { it.nodeId == "steps" || it.nodeId == "steps-text" },
      findings(document).toString(),
    )
  }

  test("only the branch the export draws is checked") {
    // A condition whose default branch holds the date, and whose comparison holds a clash.
    val clash =
      UiBuilderNode(
        id = "clash",
        componentId = "wff/part-text",
        properties =
          JsonObject(
            mapOf(
              "x" to value(160),
              "y" to value(200),
              "width" to value(130),
              "height" to value(70),
              "fontSize" to value(24),
            ),
          ),
      )
    val document =
      wrapped(
          UiBuilderNode(
            id = "condition",
            componentId = "wff/condition",
            slots = mapOf("branches" to listOf("compare", "default")),
          ),
        )
        .let {
          it.copy(
            nodes =
              it.nodes +
                mapOf(
                  "compare" to
                    UiBuilderNode(
                      "compare",
                      "wff/compare",
                      slots = mapOf("content" to listOf("clash")),
                    ),
                  "default" to
                    UiBuilderNode(
                      "default",
                      "wff/default",
                      slots = mapOf("content" to listOf("title-group")),
                    ),
                  "clash" to clash,
                ),
          )
        }
    val boxes = WatchFaceAdaptiveValidation.boxesAt(document, emptyMap())
    assertTrue("title" in boxes, boxes.keys.toString())
    assertTrue("clash" !in boxes, "the comparison's branch is not drawn: ${boxes.keys}")
  }

  test("a cue is checked at rest and as the badge it shrinks into") {
    // A label over the step slot (160, 318, 130 x 70) as the cue, 65 wide at (24, 24) in the card.
    // The validator measures text, so a cue's text is checked at the size it shrinks to.
    val base = expandable(clockFades = true)
    val card = base.nodes.getValue("expandable")
    val shape =
      UiBuilderNode(
        id = "cue-shape",
        componentId = "wff/part-text",
        properties =
          JsonObject(
            mapOf(
              "x" to value(160),
              "y" to value(318),
              "width" to value(130),
              "height" to value(70),
              "fontSize" to value(60),
            ),
          ),
      )
    val document =
      base.copy(
        nodes =
          base.nodes +
            mapOf(
              "cue-shape" to shape,
              "expandable" to
                card.copy(
                  properties =
                    JsonObject(
                      card.properties +
                        mapOf("cueX" to value(24), "cueY" to value(24), "cueSize" to value(65)),
                    ),
                  slots = card.slots + ("cue" to listOf("cue-shape")),
                ),
            ),
      )
    val rest = WatchFaceAdaptiveValidation.boxesAt(document, emptyMap()).getValue("cue-shape")
    assertEquals(listOf(160f, 318f, 290f, 388f), rest.take(4))
    val badge =
      WatchFaceAdaptiveValidation.boxesAt(document, mapOf("complication.0.expanded" to 1f))
        .getValue("cue-shape")
    // The card is at (60, 140): the badge lands at (84, 164), half size, its 60 px text at 30 px.
    assertEquals(
      listOf(84f, 164f, 149f, 199f, 30f),
      badge.take(5).map { (it * 100).roundToInt() / 100f },
    )
  }

  test("the card's own content is checked as it fades in") {
    // A 30 px label inside the card, in a group that shrinks to 0.5 while the slot is expanded.
    val base = expandable(clockFades = true)
    val label =
      UiBuilderNode(
        id = "card-label",
        componentId = "wff/part-text",
        properties =
          JsonObject(
            mapOf(
              "x" to value(20),
              "y" to value(20),
              "width" to value(290),
              "height" to value(40),
              "fontSize" to value(30),
            ),
          ),
      )
    val card = base.nodes.getValue("expandable")
    val document =
      base.copy(
        nodes =
          base.nodes +
            mapOf(
              "card-label" to label,
              "card-group" to
                group(
                  "card-group",
                  listOf("card-label", "card-shrink"),
                  "width" to 330,
                  "height" to 190,
                ),
              "card-shrink" to pose("card-shrink", "complication.0.expanded", "scale" to 0.5),
              "expandable" to card.copy(slots = card.slots + ("expanded" to listOf("card-group"))),
            ),
      )
    assertTrue(
      (WatchFaceAdaptiveValidation.TEXT_SIZE to "card-label") in codes(document, Severity.ERROR),
      findings(document).toString(),
    )
  }

  test("an expanded card over content that stays is an overlap") {
    val found = findings(expandable(clockFades = false))
    assertTrue(
      found.any {
        it.code == WatchFaceAdaptiveValidation.OVERLAP &&
          it.severity == Severity.ERROR &&
          "`expandable`" in it.message &&
          "`complication.0.expanded`" in it.message
      },
      found.toString(),
    )
  }

  test("content that fades out for the card leaves it room") {
    val found = findings(expandable(clockFades = true))
    assertTrue(
      found.none {
        it.code == WatchFaceAdaptiveValidation.OVERLAP &&
          it.severity == Severity.ERROR &&
          "`expandable`" in it.message
      },
      found.toString(),
    )
  }
}

private val fixtures by lazy {
  generateSequence(File("").absoluteFile) { it.parentFile }
    .map { File(it, "docs/design/fixtures/ui-builder") }
    .first { it.isDirectory }
}

private fun design(catalog: String, name: String): UiBuilderDocument =
  Json.decodeFromString(
    UiBuilderDocument.serializer(),
    File(fixtures, "$catalog/designs/$name.json").readText(),
  )

private val template by lazy {
  design("rc-watchface", "adaptive-watch-face")
}

private fun value(v: Any): JsonObject =
  JsonObject(
    mapOf(
      "type" to JsonPrimitive(if (v is String) "string" else "float"),
      "value" to if (v is String) JsonPrimitive(v) else JsonPrimitive(v as Number),
    ),
  )

/** This design with [id]'s properties set to [values]. */
private fun UiBuilderDocument.withWatchFaceAdaptiveValidation(
  id: String,
  vararg values: Pair<String, Any>,
): UiBuilderDocument {
  val node = nodes.getValue(id)
  val properties = JsonObject(node.properties + values.map { (k, v) -> k to value(v) })
  return copy(nodes = nodes + (id to node.copy(properties = properties)))
}

/** This design without the node [id] in [parent]'s slots. */
private fun UiBuilderDocument.without(parent: String, id: String): UiBuilderDocument {
  val node = nodes.getValue(parent)
  val slots = node.slots.mapValues { (_, ids) -> ids - id }
  return copy(nodes = nodes - id + (parent to node.copy(slots = slots)))
}

private fun findings(document: UiBuilderDocument) = WatchFaceAdaptiveValidation.findings(document)

private fun codes(document: UiBuilderDocument, severity: Severity) =
  findings(document).filter { it.severity == severity }.map { it.code to it.nodeId }

/**
 * The template with its step count wrapped in an expandable slot whose card (60, 140, 330 × 190)
 * covers the clock and clears the date above it.
 */
private fun expandable(clockFades: Boolean): UiBuilderDocument {
  val scene = template.nodes.getValue(template.roots.single())
  val card =
    UiBuilderNode(
      id = "expandable",
      componentId = "rc/expandable-slot",
      properties =
        JsonObject(
          mapOf(
            "cardX" to value(60),
            "cardY" to value(140),
            "cardWidth" to value(330),
            "cardHeight" to value(190),
          ),
        ),
      slots = mapOf("compact" to listOf("steps")),
    )
  val content = scene.slots.getValue("content").map { if (it == "steps") "expandable" else it }
  var nodes =
    template.nodes +
      mapOf(
        scene.id to scene.copy(slots = scene.slots + ("content" to content)),
        "expandable" to card,
      )
  if (clockFades) {
    val fade =
      UiBuilderNode(
        id = "clock-fade",
        componentId = "rc/state-variant",
        properties =
          JsonObject(
            mapOf(
              "state" to value("complication.0.expanded"),
              "alpha" to value(0),
              "windowEnd" to value(0.4),
            ),
          ),
      )
    val clock = nodes.getValue("clock-group")
    val clockContent = clock.slots.getValue("content") + "clock-fade"
    nodes =
      nodes +
        mapOf(
          "clock-fade" to fade,
          "clock-group" to clock.copy(slots = clock.slots + ("content" to clockContent)),
        )
  }
  return template.copy(nodes = nodes)
}

private fun pose(id: String, state: String, vararg values: Pair<String, Any>) =
  UiBuilderNode(
    id = id,
    componentId = "rc/state-variant",
    properties =
      JsonObject((listOf("state" to state) + values).toMap().mapValues { value(it.value) }),
  )

/**
 * The template with the clock shrunk to [sessionScale] for the whole editing session and, while
 * setting 0 is edited, set back to [settingScale].
 */
private fun editing(sessionScale: Float, settingScale: Float): UiBuilderDocument {
  val clock = template.nodes.getValue("clock-group")
  return template.copy(
    nodes =
      template.nodes +
        mapOf(
          "clock-editing" to pose("clock-editing", "editing", "scale" to sessionScale),
          "clock-setting" to pose("clock-setting", "editing.setting.0", "scale" to settingScale),
          "clock-group" to
            clock.copy(
              slots =
                clock.slots +
                  ("content" to
                    clock.slots["content"].orEmpty() + "clock-editing" + "clock-setting"),
            ),
        ),
  )
}

private fun group(id: String, content: List<String>, vararg values: Pair<String, Any>) =
  UiBuilderNode(
    id = id,
    componentId = "wff/group",
    properties = JsonObject(values.toMap().mapValues { value(it.value) }),
    slots = mapOf("content" to content),
  )

/** The template with the date's group wrapped in [outer]. */
private fun wrapped(outer: UiBuilderNode): UiBuilderDocument {
  val scene = template.nodes.getValue(template.roots.single())
  val content = scene.slots.getValue("content").map { if (it == "title-group") outer.id else it }
  return template.copy(
    nodes =
      template.nodes +
        mapOf(
          scene.id to scene.copy(slots = scene.slots + ("content" to content)),
          outer.id to outer,
        ),
  )
}
