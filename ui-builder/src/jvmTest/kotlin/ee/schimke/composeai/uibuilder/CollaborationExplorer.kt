package ee.schimke.composeai.uibuilder

import ee.schimke.composeai.uibuilder.editor.EditorSubmission
import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import ee.schimke.composeai.uibuilder.export.UiBuilderNode
import java.util.concurrent.atomic.AtomicLong
import java.util.stream.Collectors
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * One implementation of the collaboration rules, as [CollaborationExplorer] drives it. [S] is its
 * whole state and is never changed in place, so one state can be continued in many ways.
 */
internal interface CollaborationSubject<S> {
  val name: String

  fun start(document: UiBuilderDocument): S

  fun document(state: S): UiBuilderDocument

  fun submit(state: S, submission: EditorSubmission): SubjectAnswer<S>
}

internal sealed interface SubjectAnswer<S> {
  /**
   * [revision] is the one the answer names. [conflicts] are the overwrites reported, as the code
   * and the node it names.
   */
  data class Accepted<S>(
    val state: S,
    val revision: Int,
    val conflicts: Set<Pair<String, String?>>,
  ) : SubjectAnswer<S>

  /** [state] is what the subject holds after refusing. */
  data class Refused<S>(val state: S, val code: String, val message: String) : SubjectAnswer<S>
}

/** One thing a person can do next. [lag] is how many revisions behind the design they are. */
internal sealed interface Act {
  val who: String
  val lag: Int
    get() = 0

  data class Edit(
    override val who: String,
    override val lag: Int,
    val operations: List<DesignOperation>,
  ) : Act {
    override fun toString() =
      "$who${if (lag > 0) ", $lag behind," else ""} does " +
        operations.joinToString(" and ") { it.brief() }
  }

  data class Undo(override val who: String) : Act {
    override fun toString() = "$who undoes"
  }

  data class Redo(override val who: String) : Act {
    override fun toString() = "$who redoes"
  }
}

/** A rule that did not hold: how often, and the shortest way there. */
internal data class BrokenRule(val rule: String, val times: Long, val shortest: List<String>) {
  override fun toString(): String = "$rule ($times times), for example:\n" + steps()

  private fun steps() = shortest.withIndex().joinToString("\n") { (i, s) -> "  ${i + 1}. $s" }
}

internal data class Exploration(val commands: Long, val broken: List<BrokenRule>)

/**
 * Tries every order of every command two people can send, up to [depth] commands, on the real code
 * rather than a model of it, and checks what must hold after each one.
 *
 * The bounds are two people, a root with two slots and a node in each, and people at most
 * [maximumLag] revisions behind. What holds here is checked only within them; it is not a proof.
 *
 * With several subjects the same commands go to each, and their answers must agree too.
 */
internal class CollaborationExplorer(
  private val subjects: List<CollaborationSubject<*>>,
  private val depth: Int,
  private val maximumLag: Int = depth - 1,
  /** Checks undo and redo right after each edit, which costs two more commands for every one. */
  private val checkUndoOfEachEdit: Boolean = true,
  /**
   * Whether the subjects may disagree on refusing this undo or redo, given the operations of the
   * edit it is of and each one's refusal (null when accepted). Nothing after it is explored.
   */
  private val mayDiffer: (List<DesignOperation>, String?, String?) -> Boolean = { _, _, _ ->
    false
  },
) {
  private val commands = AtomicLong()
  private val broken = java.util.concurrent.ConcurrentHashMap<String, BrokenRule>()

  /** One subject with the state it has reached. */
  private class Run<S>(val subject: CollaborationSubject<S>, val state: S) {
    val document: UiBuilderDocument by lazy { subject.document(state) }

    fun submit(submission: EditorSubmission) = subject.submit(state, submission)

    fun at(state: S) = Run(subject, state)
  }

  private class World(
    val runs: List<Run<*>>,
    val steps: List<String>,
    /** What each revision held, to know what someone who is behind last saw. */
    val seen: Map<Int, UiBuilderDocument>,
    /** Each person's edits still standing, and the undos they can still redo, oldest first. */
    val done: Map<String, List<String>>,
    val undone: Map<String, List<Pair<String, String>>>,
    /** The revision each edit made. */
    val revisions: Map<String, Int>,
    val operations: Map<String, List<DesignOperation>>,
  ) {
    val document = runs.first().document
    val revision = document.revision
  }

  fun explore(): Exploration {
    val start =
      World(
        subjects.map { it.begin() },
        emptyList(),
        mapOf(START.revision to START),
        emptyMap(),
        emptyMap(),
        emptyMap(),
        emptyMap(),
      )
    // Ann goes first: the same orders with the names swapped say nothing new.
    val first = acts(start).filter { it.who == PEOPLE.first() }.mapNotNull { step(start, it) }
    val work =
      if (depth < 2) emptyList() else first.flatMap { world -> acts(world).map { world to it } }
    work
      .parallelStream()
      .map { (world, act) -> step(world, act)?.let { walk(it, depth - 2) } }
      .collect(Collectors.toList())
    return Exploration(commands.get(), broken.values.sortedBy { it.rule })
  }

  private fun <S> CollaborationSubject<S>.begin(): Run<*> = Run(this, start(START))

  private fun walk(world: World, remaining: Int) {
    if (remaining == 0) return
    for (act in acts(world)) step(world, act)?.let { walk(it, remaining - 1) }
  }

  private fun acts(world: World): List<Act> = buildList {
    for (who in PEOPLE) {
      for (lag in 0..minOf(maximumLag, world.steps.size)) {
        // Someone who is behind edits what they can see, which may be gone by now.
        val seen = world.seen.getValue(world.revision - lag)
        val nodes = seen.nodes.keys - ROOT
        fun last(parent: ParentSlot, node: String?) =
          seen.nodes.getValue(parent.nodeId).slots[parent.slot].orEmpty().lastOrNull { it != node }
        fun end(node: String, parent: ParentSlot) =
          DesignOperation.MoveNode(node, parent, last(parent, node))
        fun front(node: String, parent: ParentSlot) =
          listOf(DesignOperation.MoveNode(node, parent)).withLeadingAnchors(seen).single()
        fun edit(vararg operations: DesignOperation) = add(Act.Edit(who, lag, operations.toList()))
        for (node in nodes) {
          val write = DesignOperation.SetProperty(node, TEXT, text(who))
          edit(write)
          if (TEXT in seen.nodes.getValue(node).properties)
            edit(DesignOperation.RemoveNodeProperty(node, TEXT))
          edit(DesignOperation.SetModifiers(node, padding(who)))
          edit(end(node, EXTRAS))
          edit(front(node, ITEMS))
          for (other in nodes - node) edit(end(node, ParentSlot(other, "content")))
          edit(write, end(node, EXTRAS))
          if (lag == 0) edit(DesignOperation.DeleteNode(node))
        }
        edit(
          DesignOperation.InsertNode(
            UiBuilderNode("new${world.steps.size}", "m3/column"),
            ITEMS,
            last(ITEMS, null),
          ),
        )
      }
      if (world.done[who].orEmpty().isNotEmpty()) add(Act.Undo(who))
      if (world.undone[who].orEmpty().isNotEmpty()) add(Act.Redo(who))
    }
  }

  private fun step(world: World, act: Act): World? {
    val id = "op${world.steps.size}"
    val who = act.who
    val steps = world.steps + act.toString()
    val done = world.done[who].orEmpty()
    val undone = world.undone[who].orEmpty()
    val submission =
      when (act) {
        is Act.Edit -> edit(id, who, world.revision - act.lag, act.operations)
        is Act.Undo -> undo(id, who, world.revision, done.last())
        is Act.Redo -> redo(id, who, world.revision, undone.last().first)
      }
    val answers = world.runs.map { run -> check(run, world, act, id, submission, steps) }
    if (answers.any { it == null }) return null
    val first = answers.first()!!
    val reversed =
      when (act) {
        is Act.Edit -> null
        is Act.Undo -> world.operations.getValue(done.last())
        is Act.Redo -> world.operations.getValue(undone.last().second)
      }
    answers.drop(1).forEachIndexed { index, answer ->
      val names = "${subjects[0].name} and ${subjects[index + 1].name}"
      val known =
        reversed != null &&
          (first.accepted == null) != (answer!!.accepted == null) &&
          mayDiffer(reversed, first.refusal, answer.refusal)
      if (!known) differences(first, answer!!).forEach { fail("$names agree on $it", steps) }
    }
    val next = answers.map { it!!.accepted ?: return null }
    return World(
      next,
      steps,
      world.seen + (next.first().document.let { it.revision to it }),
      world.done +
        (who to
          when (act) {
            is Act.Edit -> done + id
            is Act.Undo -> done.dropLast(1)
            is Act.Redo -> done + undone.last().second
          }),
      world.undone +
        (who to
          when (act) {
            is Act.Edit -> emptyList()
            is Act.Undo -> undone + (id to done.last())
            is Act.Redo -> undone.dropLast(1)
          }),
      world.revisions + (id to world.revision + 1),
      if (act is Act.Edit) world.operations + (id to act.operations) else world.operations,
    )
  }

  private class Checked(
    /** Null when the command was refused. */
    val accepted: Run<*>?,
    val refusal: String?,
    val conflicts: Set<Pair<String, String?>>,
  )

  private fun differences(one: Checked, other: Checked): List<String> = buildList {
    if ((one.accepted == null) != (other.accepted == null))
      add("whether a command is refused (${one.refusal} and ${other.refusal})")
    else if (one.accepted != null && other.accepted != null) {
      if (one.accepted.document.authored() != other.accepted.document.authored())
        add("the design a command leaves")
      if (one.conflicts != other.conflicts) add("which overwrites a command reports")
    }
  }

  /** Sends [submission] to one subject and checks the rules. Null when nothing can follow. */
  private fun <S> check(
    run: Run<S>,
    world: World,
    act: Act,
    id: String,
    submission: EditorSubmission,
    steps: List<String>,
  ): Checked? {
    fun broken(rule: String) = fail("${run.subject.name}: $rule", steps)

    fun send(at: Run<S>, submission: EditorSubmission): SubjectAnswer<S>? {
      commands.incrementAndGet()
      return try {
        at.submit(submission)
      } catch (failure: Exception) {
        broken("a command is answered, never thrown out of (${failure.message})")
        null
      }
    }

    val answer = send(run, submission) ?: return null
    if (answer is SubjectAnswer.Refused) {
      if (run.at(answer.state).document != run.document) broken("a refused command changes nothing")
      return Checked(null, answer.code, emptySet())
    }
    answer as SubjectAnswer.Accepted
    val next = run.at(answer.state)
    if (next.document.revision != run.document.revision + 1)
      broken("an accepted command is one revision")
    next.document.treeIssue()?.let { broken("the design stays one tree ($it)") }

    if (act is Act.Edit && act.lag > 0) {
      val seen = world.seen.getValue(world.revision - act.lag)
      for (operation in act.operations) {
        val overwritten = operation.overwrites(seen, run.document) ?: continue
        if (overwritten !in answer.conflicts)
          broken(
            "an overwrite of something its author had not seen is reported (${overwritten.first})",
          )
      }
    }
    // Undoing an insert, or redoing a delete, takes a node out. It must be as that edit left or
    // found it, or someone's later work on it goes too.
    val edit =
      when (act) {
        is Act.Edit -> null
        is Act.Undo -> world.revisions.getValue(world.done.getValue(act.who).last())
        is Act.Redo -> world.revisions.getValue(world.undone.getValue(act.who).last().second) - 1
      }
    if (edit != null) {
      val then = world.seen.getValue(edit).nodes
      for (gone in run.document.nodes.keys - next.document.nodes.keys) if (
        run.document.nodes.getValue(gone).authored() != then[gone]?.authored()
      )
        broken("undo and redo take out nothing that was changed since")
    }
    if (act is Act.Edit && checkUndoOfEachEdit) {
      val revision = next.document.revision
      when (val undone = send(next, undo("undo-$id", act.who, revision, id))) {
        null -> Unit
        is SubjectAnswer.Refused -> broken("what was just done can be undone (${undone.code})")
        is SubjectAnswer.Accepted -> {
          val back = run.at(undone.state)
          if (back.document.authored() != run.document.authored())
            broken("undo puts the design back as it was")
          when (val redone = send(back, redo("redo-$id", act.who, revision + 1, "undo-$id"))) {
            null -> Unit
            is SubjectAnswer.Refused ->
              broken("what was just undone can be redone (${redone.code})")
            is SubjectAnswer.Accepted ->
              if (run.at(redone.state).document.authored() != next.document.authored())
                broken("redo puts the change back as it was")
          }
        }
      }
    }
    return Checked(next, null, answer.conflicts)
  }

  private fun fail(rule: String, steps: List<String>) {
    broken.merge(rule, BrokenRule(rule, 1, steps)) { a, b ->
      BrokenRule(rule, a.times + 1, minOf(a.shortest, b.shortest, BY_LENGTH))
    }
  }

  private fun edit(id: String, who: String, base: Int, operations: List<DesignOperation>) =
    EditorSubmission.Batch(DesignCommand(START.id, id, who, "$who-client", base, operations))

  private fun undo(id: String, who: String, base: Int, target: String) =
    EditorSubmission.Undo(UndoCommand(START.id, id, who, "$who-client", base, target))

  private fun redo(id: String, who: String, base: Int, target: String) =
    EditorSubmission.Redo(RedoCommand(START.id, id, who, "$who-client", base, target))

  companion object {
    val PEOPLE = listOf("Ann", "Bob")
    private const val ROOT = "root"
    private const val TEXT = "text"
    private val ITEMS = ParentSlot(ROOT, "items")
    private val EXTRAS = ParentSlot(ROOT, "extras")
    private val BY_LENGTH = compareBy<List<String>>({ it.size }, { it.joinToString() })

    private fun text(value: String) = buildJsonObject {
      put("type", "string")
      put("value", value)
    }

    private fun padding(who: String) =
      JsonArray(
        listOf(
          buildJsonObject {
            put("type", "padding")
            for (side in listOf("startDp", "topDp", "endDp", "bottomDp")) put(
              side,
              if (who == "Ann") 4 else 8,
            )
          },
        ),
      )

    val START: UiBuilderDocument =
      UiBuilderDocument(
        schema = "compose-ui-builder-document/v1",
        id = "design",
        title = "Design",
        revision = 0,
        catalogPin = JsonObject(emptyMap()),
        environment = JsonObject(emptyMap()),
        stateVariables = JsonObject(emptyMap()),
        roots = listOf(ROOT),
        nodes =
          listOf(
              UiBuilderNode(
                ROOT,
                "m3/column",
                slots = mapOf("items" to listOf("a"), "extras" to listOf("b")),
              ),
              UiBuilderNode("a", "m3/column", JsonObject(mapOf(TEXT to text("start")))),
              UiBuilderNode("b", "m3/column"),
            )
            .associateBy { it.id },
      )
  }
}

/** The conflict [this] must report when its author saw [seen] and the design holds [now]. */
private fun DesignOperation.overwrites(
  seen: UiBuilderDocument,
  now: UiBuilderDocument,
): Pair<String, String>? {
  fun <T> changed(node: String, code: String, read: (UiBuilderDocument) -> T) =
    (code to node).takeIf { read(seen) != read(now) }
  return when (this) {
    is DesignOperation.SetProperty ->
      changed(nodeId, "STALE_PROPERTY_WRITE") { it.nodes[nodeId]?.properties?.get(property) }
    is DesignOperation.RemoveNodeProperty ->
      changed(nodeId, "STALE_PROPERTY_WRITE") { it.nodes[nodeId]?.properties?.get(property) }
    is DesignOperation.SetModifiers ->
      changed(nodeId, "STALE_PROPERTY_WRITE") { it.nodes[nodeId]?.modifiers }
    is DesignOperation.MoveNode ->
      changed(nodeId, "STALE_MOVE") { document ->
        document.nodes.values.firstNotNullOfOrNull { parent ->
          parent.slots.entries
            .firstOrNull { nodeId in it.value }
            ?.let { ParentSlot(parent.id, it.key) }
        }
      }
    else -> null
  }
}

/** Why [this] is not one tree holding every node once, or null when it is. */
private fun UiBuilderDocument.treeIssue(): String? {
  val placed = roots + nodes.values.flatMap { node -> node.slots.values.flatten() }
  if (roots.size != 1) return "${roots.size} roots"
  placed
    .firstOrNull { it !in nodes }
    ?.let {
      return "a place names a missing node"
    }
  if (placed.size != placed.toSet().size) return "a node is in two places"
  val reached = mutableSetOf<String>()
  fun visit(id: String) {
    if (reached.add(id)) nodes.getValue(id).slots.values.flatten().forEach(::visit)
  }
  roots.forEach(::visit)
  return if (reached != nodes.keys) "a node is not reachable from the root" else null
}

/**
 * What people made, without the revision or anything a host stamps. An emptied slot and one never
 * filled are the same design.
 */
private fun UiBuilderDocument.authored(): Any = roots to nodes.mapValues { it.value.authored() }

private fun UiBuilderNode.authored() = copy(slots = slots.filterValues { it.isNotEmpty() })

private fun DesignOperation.brief(): String =
  when (this) {
    is DesignOperation.SetProperty -> "set $property of $nodeId"
    is DesignOperation.RemoveNodeProperty -> "unset $property of $nodeId"
    is DesignOperation.SetModifiers -> "set the modifiers of $nodeId"
    is DesignOperation.MoveNode -> "move $nodeId to ${parent?.slot}"
    is DesignOperation.DeleteNode -> "delete $nodeId"
    is DesignOperation.InsertNode -> "insert ${node.id}"
    else -> toString()
  }
