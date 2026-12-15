package ee.schimke.composeai.uibuilder.export

import ee.schimke.composeai.discovery.ComponentRecord

/**
 * `RemoteButton`'s label overload (`label`, `secondaryLabel`, `icon` slots). remote-m3-catalog
 * publishes it as a builtin with no record of its own; the export writes it from the `label`
 * overload in the catalog's `remote-m3/remote-button` record ([withLabelButton]).
 */
public const val REMOTE_LABEL_BUTTON_ID: String = "remote-m3/remote-label-button"

/** The record the label button is written from: the button's, narrowed to its `label` overload. */
private const val REMOTE_BUTTON_ID: String = "remote-m3/remote-button"

/**
 * [this] with a [REMOTE_LABEL_BUTTON_ID] record added when the caller supplies none: the
 * `remote-m3/remote-button` record narrowed to the overload that declares `label`. `label` moves
 * ahead of the defaulted parameters, so the emitter names it rather than writing a trailing lambda
 * that matches the `content` overload too. The painters are left out: the emitter writes
 * `containerPainter` itself ([REMOTE_CONTAINER_IMAGE_PROPERTY]). Unchanged when the button's record
 * has no such overload, so the label button is then refused as a component with no record.
 */
public fun Map<String, ComponentRecord>.withLabelButton(): Map<String, ComponentRecord> {
  if (REMOTE_LABEL_BUTTON_ID in this) return this
  val button = this[REMOTE_BUTTON_ID] ?: return this
  val overload =
    button.overloads.firstOrNull { o -> o.parameters.any { it.name == "label" } } ?: return this
  val kept =
    overload.parameters.filterNot {
      it.name in setOf("containerPainter", "disabledContainerPainter")
    }
  val label = kept.first { it.name == "label" }
  val rest = kept - label
  val at = rest.indexOfFirst { it.name == "modifier" }.let { if (it < 0) 0 else it + 1 }
  val parameters = rest.take(at) + label + rest.drop(at)
  return this +
    (REMOTE_LABEL_BUTTON_ID to
      button
        .newBuilder()
        .also {
          it.canonicalId = "${button.canonicalId}#label"
          it.componentIds = listOf(REMOTE_LABEL_BUTTON_ID)
          it.parameters = parameters
          it.overloads = listOf(overload)
        }
        .build())
}

/**
 * The asset whose picture fills a button's or card's container (`containerPainter` overloads,
 * written `painterRemoteImageBitmap(…)`). A stated property, since the record holds the overload
 * without one.
 */
public const val REMOTE_CONTAINER_IMAGE_PROPERTY: String = "containerImageKey"

/** The components [REMOTE_CONTAINER_IMAGE_PROPERTY] is offered on. */
public val REMOTE_CONTAINER_PAINTER_IDS: Set<String> =
  setOf(REMOTE_BUTTON_ID, REMOTE_LABEL_BUTTON_ID, "remote-m3/remote-card")

/** `RemoteIcon`, whose `imageVector` a design names by Material icon key. */
public const val REMOTE_ICON_COMPONENT_ID: String = "remote-m3/remote-icon"

/** `RemoteHorizontalPageIndicator`, written by hand: its state is built from two properties. */
public const val REMOTE_HORIZONTAL_PAGE_INDICATOR_ID: String =
  "remote-m3/remote-horizontal-page-indicator"

/** `RemoteVerticalPageIndicator`; see [REMOTE_HORIZONTAL_PAGE_INDICATOR_ID]. */
public const val REMOTE_VERTICAL_PAGE_INDICATOR_ID: String =
  "remote-m3/remote-vertical-page-indicator"

/**
 * The icon a `remote-m3/remote-icon` draws when its design names none: the published catalog's own
 * default for `imageVector`, so the canvas, the browser preview and the export agree on one glyph.
 */
public const val REMOTE_ICON_DEFAULT_KEY: String = "addCircle"
