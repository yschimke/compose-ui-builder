package ee.schimke.composeai.uibuilder

import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.editor.EditorSubmission
import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The cases of `docs/design/UI_BUILDER_COLLABORATION_SPEC.md`, which other platforms replay, on
 * both implementations here: [CollaborationReducer] and the hosted service.
 */
val CollaborationSpecCasesTest by testSuite {
  for (case in SpecCases.cases) for (subject in listOf(EditorSubject, HostedSubject)) test(
    "${case.name}, on the ${subject.name}",
  ) {
    SpecCases.replay(subject, case)
  }
  test("the cases start from the design the model check starts from") {
    assertEquals(SpecCases.start, SpecCases.design(CollaborationExplorer.START))
  }
  test("every rule a case names is in the spec, and every rule is in a case or says why not") {
    val spec = File(SpecCases.folder, "UI_BUILDER_COLLABORATION_SPEC.md").readText()
    val rules = Regex("""(?m)^- \*\*([A-Z]\d+)\*\*((?:.*\n)(?: .*\n)*)""").findAll(spec).toList()
    val named = SpecCases.cases.flatMap { it.rules }.toSet()
    assertEquals(emptySet(), named - rules.map { it.groupValues[1] }.toSet(), "not in the spec")
    val uncovered =
      rules
        .filter { it.groupValues[1] !in named && "*(no case)*" !in it.groupValues[2] }
        .map { it.groupValues[1] }
    assertTrue(uncovered.isEmpty(), "no case for $uncovered")
  }
}

private object SpecCases {
  class Case(val name: String, val rules: List<String>, val steps: List<JsonObject>)

  val folder: File by lazy {
    generateSequence(File("").absoluteFile) { it.parentFile }
      .map { File(it, "docs/design") }
      .first { it.isDirectory }
  }
  private val file: JsonObject by lazy {
    Json.parseToJsonElement(File(folder, "ui-builder-collaboration-cases.json").readText())
      .jsonObject
  }
  val start: JsonElement by lazy { file.getValue("start").jsonObject.getValue("nodes") }
  // Read while tests are discovered, since each case is a test.
  val cases: List<Case> by lazy {
    file.getValue("cases").jsonArray.map { case ->
      Case(
        case.jsonObject.string("name"),
        case.jsonObject.getValue("rules").jsonArray.map { it.jsonPrimitive.content },
        case.jsonObject.getValue("steps").jsonArray.map { it.jsonObject },
      )
    }
  }

  fun <S> replay(subject: CollaborationSubject<S>, case: Case) {
    var state = subject.start(CollaborationExplorer.START)
    for (step in case.steps) {
      val id = step.string("id")
      val then = step.getValue("then").jsonObject
      val before = subject.document(state)
      when (val answer = subject.submit(state, submission(step))) {
        is SubjectAnswer.Refused -> {
          val codes = then["refused"]?.jsonArray?.map { it.jsonPrimitive.content }
          assertTrue(codes != null, "$id is refused: ${answer.code} ${answer.message}")
          assertTrue(answer.code in codes, "$id is refused as ${answer.code}, not one of $codes")
          state = answer.state
          assertUnchanged(before, subject.document(state), "$id is refused")
        }
        is SubjectAnswer.Accepted -> {
          assertTrue("refused" !in then, "$id is accepted, not refused as ${then["refused"]}")
          state = answer.state
          val overwrites =
            then.getValue("overwrites").jsonArray.map { pair ->
              pair.jsonArray.map { it.jsonPrimitive.content }.let { (code, node) -> code to node }
            }
          assertEquals<Set<Pair<String, String?>>>(
            overwrites.toSet(),
            answer.conflicts,
            "$id reports",
          )
          // A retry is answered as it was the first time, and the design has moved on since.
          val first = case.steps.first { it.string("id") == id }
          val retry = first !== step && JsonObject(first - "then") == JsonObject(step - "then")
          val document = subject.document(state)
          val revision = then.getValue("revision").jsonPrimitive.int
          assertEquals(revision, answer.revision, "$id is answered with its revision")
          if (retry) {
            assertEquals(first["then"], then, "the case gives $id the same answer twice")
            assertUnchanged(before, document, "$id is a retry")
          } else {
            assertEquals(revision, document.revision, id)
            assertEquals(then.getValue("design"), design(document), "the design after $id")
          }
        }
      }
    }
  }

  private fun assertUnchanged(before: UiBuilderDocument, after: UiBuilderDocument, why: String) {
    assertEquals(before.revision, after.revision, "$why and adds no revision")
    assertEquals(design(before), design(after), "$why and changes nothing")
  }

  private fun submission(step: JsonObject): EditorSubmission {
    val design = CollaborationExplorer.START.id
    val id = step.string("id")
    val by = step.string("by")
    val base = step.getValue("base").jsonPrimitive.int
    step["undo"]?.let {
      return EditorSubmission.Undo(
        UndoCommand(design, id, by, "$by-client", base, it.jsonPrimitive.content),
      )
    }
    step["redo"]?.let {
      return EditorSubmission.Redo(
        RedoCommand(design, id, by, "$by-client", base, it.jsonPrimitive.content),
      )
    }
    val operations = Json.decodeFromJsonElement<List<DesignOperation>>(step.getValue("edit"))
    return EditorSubmission.Batch(DesignCommand(design, id, by, "$by-client", base, operations))
  }

  /** [document] as the cases write one: what people made, leaving out what is empty. */
  fun design(document: UiBuilderDocument): JsonElement = buildJsonObject {
    for (node in document.nodes.values) put(
      node.id,
      buildJsonObject {
        val slots = node.slots.filterValues { it.isNotEmpty() }
        if (slots.isNotEmpty()) put("slots", Json.parseToJsonElement(Json.encodeToString(slots)))
        if (node.properties.isNotEmpty()) put("properties", node.properties)
        if (node.modifiers.isNotEmpty()) put("modifiers", node.modifiers)
      },
    )
  }

  private fun JsonObject.string(name: String) = getValue(name).jsonPrimitive.content
}
