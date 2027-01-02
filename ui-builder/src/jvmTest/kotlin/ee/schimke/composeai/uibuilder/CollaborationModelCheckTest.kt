package ee.schimke.composeai.uibuilder

import de.infix.testBalloon.framework.core.TestConfig
import de.infix.testBalloon.framework.core.testScope
import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.client.toProtocolSubmission
import ee.schimke.composeai.uibuilder.editor.EditorSubmission
import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import ee.schimke.composeai.uibuilder.export.toDesignDocumentV1
import ee.schimke.composeai.uibuilder.export.toUiBuilderDocument
import ee.schimke.composeai.uibuilder.protocol.AcceptedOutcomeV1
import ee.schimke.composeai.uibuilder.protocol.ApplyOperationRequestV1
import ee.schimke.composeai.uibuilder.protocol.CatalogCapabilityV1
import ee.schimke.composeai.uibuilder.protocol.DesignAccessActionV1
import ee.schimke.composeai.uibuilder.protocol.DesignAccessRoleV1
import ee.schimke.composeai.uibuilder.protocol.DesignDocumentV1
import ee.schimke.composeai.uibuilder.protocol.DesignEnvironmentV1
import ee.schimke.composeai.uibuilder.protocol.DesignNodeV1
import ee.schimke.composeai.uibuilder.protocol.GrantActorAccessMutationV1
import ee.schimke.composeai.uibuilder.protocol.LayoutDirectionV1
import ee.schimke.composeai.uibuilder.protocol.RejectedOutcomeV1
import ee.schimke.composeai.uibuilder.protocol.ThemeV1
import ee.schimke.composeai.uibuilder.service.AuthenticatedUiBuilderActor
import ee.schimke.composeai.uibuilder.service.CurrentM3UiBuilderCatalogExecutor
import ee.schimke.composeai.uibuilder.service.PersistentUiBuilderService
import ee.schimke.composeai.uibuilder.service.ProtocolRequestMapping
import ee.schimke.composeai.uibuilder.service.UiBuilderCatalogExecutor
import ee.schimke.composeai.uibuilder.service.UiBuilderProtocolMapper
import ee.schimke.composeai.uibuilder.service.UiBuilderServiceCall
import ee.schimke.composeai.uibuilder.service.UiBuilderServiceRequest
import ee.schimke.composeai.uibuilder.service.UiBuilderServiceResponse
import ee.schimke.composeai.uibuilder.service.UiBuilderStateStorage
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

/**
 * Every short order of commands from two people, on the two implementations of the collaboration
 * rules: [CollaborationReducer] here and [PersistentUiBuilderService] on a host. See
 * [CollaborationExplorer] for the rules and the bounds.
 *
 * Not explored: environment, state variable, event, component and host logic edits, and two people
 * writing the same value.
 */
val CollaborationModelCheckTest by
  testSuite(testConfig = TestConfig.testScope(isEnabled = false)) {
    test("the editor's reducer keeps every rule in every short order of commands") {
      holds(CollaborationExplorer(listOf(EditorSubject), depth = 3))
    }
    test("the editor's reducer and the hosted service answer every short order alike") {
      holds(
        CollaborationExplorer(
          listOf(EditorSubject, HostedSubject),
          depth = 3,
          maximumLag = 1,
          checkUndoOfEachEdit = false,
          mayDiffer = { edit, editor, service ->
            when {
              // The service takes a move back only while the node is as the move left it. The
              // editor takes it back around later work on the node, which it keeps.
              editor == null && service == UNSAFE -> edit.any { it is DesignOperation.MoveNode }
              // The editor goes by who wrote last and the service by the value, so they part when
              // someone has since unset what was already unset.
              editor == UNSAFE && service == null ->
                edit.any { it is DesignOperation.RemoveNodeProperty }
              else -> false
            }
          },
        ),
      )
    }
  }

private const val UNSAFE = "UNSAFE_COMPENSATION"

private fun holds(explorer: CollaborationExplorer) {
  val result = explorer.explore()
  assertTrue(result.broken.isEmpty(), result.broken.joinToString("\n\n", prefix = "\n"))
}

/** [CollaborationReducer]: the editor's own state and every locally stored design. */
internal object EditorSubject : CollaborationSubject<CollaborationState> {
  override val name = "editor"

  override fun start(document: UiBuilderDocument) = CollaborationState(document)

  override fun document(state: CollaborationState) = state.document

  override fun submit(
    state: CollaborationState,
    submission: EditorSubmission,
  ): SubjectAnswer<CollaborationState> {
    val application =
      when (submission) {
        is EditorSubmission.Batch ->
          CollaborationReducer.apply(state, submission.command, { _, _, _, _ -> null })
        is EditorSubmission.Undo -> CollaborationReducer.undo(state, submission.command)
        is EditorSubmission.Redo -> CollaborationReducer.redo(state, submission.command)
      }
    return when (val outcome = application.outcome) {
      is CommandOutcome.Accepted ->
        SubjectAnswer.Accepted(
          application.state,
          outcome.committedRevision,
          outcome.conflicts.map { it.code.name to it.nodeId }.toSet(),
        )
      is CommandOutcome.Rejected ->
        SubjectAnswer.Refused(application.state, outcome.code.name, outcome.message)
    }
  }
}

/** [PersistentUiBuilderService], reopened from its stored bytes for every command. */
internal object HostedSubject : CollaborationSubject<HostedSubject.Stored> {
  override val name = "service"

  class Stored(val bytes: ByteArray, val document: UiBuilderDocument)

  private val owner = CollaborationExplorer.PEOPLE[0]
  private val other = CollaborationExplorer.PEOPLE[1]

  private val published: UiBuilderCatalogExecutor by lazy {
    CurrentM3UiBuilderCatalogExecutor.Builder()
      .also {
        it.published =
          mapOf(
            "m3-catalog" to
              Json.decodeFromString<CatalogCapabilityV1>(
                checkNotNull(javaClass.getResource("/m3-catalog-capabilities-v1.json")).readText(),
              ),
          )
      }
      .build()
  }

  /** The catalog's own rules are not what is checked here, so every value is good. */
  private val catalogs: UiBuilderCatalogExecutor by lazy {
    object : UiBuilderCatalogExecutor by published {
      override fun validate(document: DesignDocumentV1, catalog: CatalogCapabilityV1) = null

      override fun validateWrite(
        catalog: CatalogCapabilityV1,
        document: DesignDocumentV1,
        node: DesignNodeV1,
        property: String,
      ) = null

      override fun validateDelete(
        catalog: CatalogCapabilityV1,
        document: DesignDocumentV1,
        nodeId: String,
      ) = null
    }
  }

  private class Bytes(var value: ByteArray?) : UiBuilderStateStorage {
    override fun load() = value

    override fun replace(value: ByteArray) {
      this.value = value
    }
  }

  private fun service(bytes: Bytes) =
    PersistentUiBuilderService(
      storage = bytes,
      catalogs = catalogs,
      exporter = { _ -> error("nothing is exported here") },
      clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC),
    )

  private fun PersistentUiBuilderService.ask(who: String, request: UiBuilderServiceRequest) =
    runBlocking {
      execute(UiBuilderServiceCall(AuthenticatedUiBuilderActor(who), request))
    }

  private fun PersistentUiBuilderService.stored(bytes: Bytes): Stored {
    val open = UiBuilderServiceRequest.OpenDesign(CollaborationExplorer.START.id)
    val answer = ask(owner, open) as UiBuilderServiceResponse.Snapshot
    return Stored(
      checkNotNull(bytes.value),
      answer.snapshot.state.document.toUiBuilderDocument(),
    )
  }

  override fun start(document: UiBuilderDocument): Stored {
    val bytes = Bytes(null)
    val service = service(bytes)
    val pin = checkNotNull(catalogs.reference(catalogs.listCatalogs().first()))
    val environment =
      DesignEnvironmentV1(
        widthDp = 400,
        heightDp = 800,
        density = 1.0,
        theme = ThemeV1.LIGHT,
        locale = "en",
        fontScale = 1.0,
        layoutDirection = LayoutDirectionV1.LTR,
      )
    val seed =
      document
        .copy(
          catalogPin = Json.encodeToJsonElement(pin).jsonObject,
          environment = Json.encodeToJsonElement(environment).jsonObject,
        )
        .toDesignDocumentV1()
    val created = service.ask(owner, UiBuilderServiceRequest.CreateDesign(seed))
    check(created is UiBuilderServiceResponse.Snapshot) { "$created" }
    val write = listOf(DesignAccessActionV1.READ, DesignAccessActionV1.WRITE)
    val grants = listOf(GrantActorAccessMutationV1(other, DesignAccessRoleV1.EDITOR, write))
    val granted =
      service.ask(owner, UiBuilderServiceRequest.UpdateDesignAccess(document.id, 0, grants))
    check(granted is UiBuilderServiceResponse.DesignAccess) { "$granted" }
    return service.stored(bytes)
  }

  override fun document(state: Stored) = state.document

  override fun submit(state: Stored, submission: EditorSubmission): SubjectAnswer<Stored> {
    val bytes = Bytes(state.bytes)
    val service = service(bytes)
    val (who, client, base) =
      when (submission) {
        is EditorSubmission.Batch ->
          submission.command.run { Triple(actorId, clientId, baseRevision) }
        is EditorSubmission.Undo ->
          submission.command.run { Triple(actorId, clientId, baseRevision) }
        is EditorSubmission.Redo ->
          submission.command.run { Triple(actorId, clientId, baseRevision) }
      }
    val request = ApplyOperationRequestV1(submission.toProtocolSubmission(who, client, base))
    val call =
      UiBuilderProtocolMapper.toServiceCall(AuthenticatedUiBuilderActor(who), request)
        as ProtocolRequestMapping.Mapped
    val answer = runBlocking { service.execute(call.call) }
    check(answer is UiBuilderServiceResponse.OperationOutcome) { "$answer" }
    return when (val outcome = answer.outcome) {
      is AcceptedOutcomeV1 ->
        SubjectAnswer.Accepted(
          service.stored(bytes),
          outcome.committedRevision.toInt(),
          outcome.conflicts.map { it.code.name to it.nodeId }.toSet(),
        )
      is RejectedOutcomeV1 ->
        SubjectAnswer.Refused(service.stored(bytes), outcome.code.name, outcome.message)
    }
  }
}
