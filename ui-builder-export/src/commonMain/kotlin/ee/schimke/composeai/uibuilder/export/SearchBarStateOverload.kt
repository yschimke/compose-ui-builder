package ee.schimke.composeai.uibuilder.export

import ee.schimke.composeai.discovery.ComponentRecordFile
import ee.schimke.composeai.discovery.ScreenNode
import ee.schimke.composeai.discovery.ScreenValue

/**
 * `m3/search-bar`'s `expanded`, written for the `SearchBar` overload the catalog's record carries.
 *
 * The builder authors a search bar by `expanded`, the parameter of the older `SearchBar(inputField,
 * expanded, onExpandedChange, …)`. m3-catalog's preview now calls `SearchBar(state, inputField,
 * …)`, and a record carries only the overload its previews call, so against that record every
 * search bar refused with "`SearchBar` has no parameter `expanded`". A record that still carries
 * `expanded` (the editor's own frozen one) is left as it was.
 *
 * Against a state record a collapsed bar is `state = rememberSearchBarState(initialValue =
 * SearchBarValue.Collapsed)`. An expanded one is refused: that overload draws only the bar, and the
 * expanded view is a separate `ExpandedFullScreenSearchBar` the catalog does not offer, so the
 * export would not show what the canvas does.
 */
internal object SearchBarStateOverload {
  private const val COMPONENT = "m3/search-bar"
  private const val EXPANDED = "expanded"
  private const val STATE = "state"
  private const val SEARCH_BAR_VALUE = "androidx.compose.material3.SearchBarValue"

  private val COLLAPSED_STATE =
    ScreenValue.Construct(
      callableFqn = "androidx.compose.material3.rememberSearchBarState",
      named =
        mapOf(
          "initialValue" to
            ScreenValue.Reference(
              rootFqn = SEARCH_BAR_VALUE,
              members = listOf("Collapsed"),
              typeFqn = SEARCH_BAR_VALUE,
            ),
        ),
      typeFqn = "androidx.compose.material3.SearchBarState",
      requiredOptIns = listOf("androidx.compose.material3.ExperimentalMaterial3Api"),
    )

  /** Whether [record]'s `m3/search-bar` is the state overload: `state` and no `expanded`. */
  fun appliesTo(record: ComponentRecordFile): Boolean {
    val candidates = record.components.filter { COMPONENT in it.componentIds }
    val parameters = candidates.singleOrNull()?.parameters?.map { it.name } ?: return false
    return STATE in parameters && EXPANDED !in parameters
  }

  /**
   * [projected] with every search bar written for [record]'s overload, or why one cannot be: a
   * refusal carries the reasons, as a projection refusal does.
   */
  fun adapt(
    projected: ScreenDocumentProjection.Outcome.Projected,
    record: ComponentRecordFile,
  ): ScreenDocumentProjection.Outcome {
    if (!appliesTo(record)) return projected
    val reasons = mutableListOf<String>()
    fun walk(node: ScreenNode): ScreenNode {
      val slots = node.slots.mapValues { (_, children) -> children.map(::walk) }
      val adapted = if (slots == node.slots) node else node.copy(slots = slots)
      if (adapted.componentId != COMPONENT || EXPANDED !in adapted.arguments) return adapted
      if (STATE in adapted.arguments) return adapted
      val expanded = adapted.arguments.getValue(EXPANDED)
      when {
        expanded is ScreenValue.Bool && !expanded.value ->
          return adapted.copy(arguments = adapted.arguments - EXPANDED + (STATE to COLLAPSED_STATE))
        expanded is ScreenValue.Bool ->
          reasons +=
            "an expanded `SearchBar` cannot be written: the overload this catalog records, " +
              "`SearchBar(state, inputField)`, draws only the collapsed bar, and its expanded " +
              "view is a separate `ExpandedFullScreenSearchBar` the catalog does not offer"
        else ->
          reasons +=
            "a `SearchBar`'s `expanded` must be a literal boolean: the overload this catalog " +
              "records takes its initial value through `rememberSearchBarState`"
      }
      return adapted
    }
    val document = projected.document
    val walked =
      document.copy(
        root = walk(document.root),
        functions = document.functions.map { it.copy(root = walk(it.root)) },
      )
    val frameSlots = projected.frameSlots.mapValues { (_, nodes) -> nodes.map(::walk) }
    if (reasons.isNotEmpty()) return ScreenDocumentProjection.Outcome.Refused(reasons.distinct())
    return if (walked == document && frameSlots == projected.frameSlots) projected
    else projected.copy(document = walked, frameSlots = frameSlots)
  }
}
