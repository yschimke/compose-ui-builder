package ee.schimke.composeai.uibuilder.editor

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import ee.schimke.composeai.rcplayer.compose.RcComposePlayer
import ee.schimke.composeai.rcplayer.runtime.RcNamedValue
import ee.schimke.composeai.uibuilder.LocalUiBuilderAssetBitmaps
import ee.schimke.composeai.uibuilder.LocalUiBuilderFontFamilies
import ee.schimke.composeai.uibuilder.ResolvedUiBuilderAsset
import ee.schimke.composeai.uibuilder.canvas.hostTypefaces
import ee.schimke.composeai.uibuilder.canvas.isWffAmbient
import ee.schimke.composeai.uibuilder.decodeUiBuilderAssetBitmap
import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import ee.schimke.composeai.uibuilder.export.WatchFaceRemoteComposeSourceFormat
import ee.schimke.composeai.uibuilder.export.WatchFaceXmlExporter
import ee.schimke.composeai.uibuilder.fontFamilyOf
import ee.schimke.composeai.uibuilder.resolveAsset
import ee.schimke.watchface.remote.WatchFaceAdaptive
import ee.schimke.watchface.remote.WatchFaceData
import ee.schimke.watchface.remote.WatchFaceNode
import ee.schimke.watchface.remote.WatchFaceStates
import ee.schimke.watchface.remote.WatchFaceTreeNote
import ee.schimke.watchface.remote.captureRemoteWatchFace
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The Preview of a Remote Compose watch face catalog (watchface-tools' `rc-watchface`, whose
 * designs are written as [WatchFaceRemoteComposeSourceFormat]): watchface-remote plays the design
 * itself, with a simulated host's named values ([RemoteWatchFaceHost]) the viewer sets above it.
 */
internal object WatchFaceRemotePreview : LocalDocumentPreview {
  override val formatId: String = WatchFaceRemoteComposeSourceFormat.id

  @Composable
  override fun rememberSession(documentId: String): LocalDocumentPreviewSession {
    val scope = rememberCoroutineScope()
    return remember(documentId) { Session(RemoteWatchFaceHostState(scope)) }
  }

  private class Session(val state: RemoteWatchFaceHostState) : LocalDocumentPreviewSession {
    val host: RemoteWatchFaceHost
      get() = state.host

    @Composable
    override fun Controls(document: UiBuilderDocument, modifier: Modifier) {
      RemoteWatchFaceHostControls(document, state, modifier)
    }

    @Composable
    override fun Pane(
      document: UiBuilderDocument,
      modifier: Modifier,
      timeRunning: Boolean,
      onTimeRunningChange: ((Boolean) -> Unit)?,
      onCommitProperties: ((nodeId: String, drafts: Map<String, String>) -> Unit)?,
    ) {
      val layoutStates = remember(document.nodes) { document.hasLayoutStates() }
      Column(modifier) {
        RemoteWatchFacePreviewPane(
          document,
          host,
          Modifier.weight(1f).fillMaxWidth(),
          timeRunning,
          onTimeRunningChange,
        )
        if (layoutStates) {
          WatchFaceTimelineLane(document, state, onCommitProperties, Modifier.fillMaxWidth())
        }
      }
    }
  }
}

/**
 * What the host would be telling a Remote Compose watch face, simulated in the Preview pane: the
 * named values in watchface-remote's "What a host supplies". Editor state, never the design's.
 */
internal data class RemoteWatchFaceHost(
  val ambient: Boolean = false,
  /** `watchface.inset.bottom`: the height in face pixels of a strip the system claims. */
  val insetBottom: Float = 0f,
  /** `watchface.motion.reduced`: layout states land at once. */
  val reducedMotion: Boolean = false,
  /**
   * `watchface.complication.<slot>.expanded`, for every slot the viewer has expanded: true while it
   * is, false once cleared (kept, so the player hears the 0).
   */
  val expanded: Map<Int, Boolean> = emptyMap(),
  /** A held point in one state's transition, the timeline's scrub; null while the host plays. */
  val scrub: RemoteWatchFaceScrub? = null,
) {
  /**
   * The player's named values, as a host sets them (`USER:` names). While [scrub] holds a point,
   * the face is told that state's value at that progress, with reduced motion on so its channel
   * lands there at once: an exact still, and nothing else on.
   */
  fun namedValues(): Map<String, RcNamedValue> {
    val scrubbed = scrub
    val inset =
      when {
        scrubbed == null -> insetBottom
        scrubbed.state == WatchFaceStates.INSET_BOTTOM_ID ->
          scrubbed.progress * scrubbed.insetAuthored
        else -> 0f
      }
    val slots =
      expanded.mapValues { (_, on) -> if (scrubbed == null && on) 1f else 0f } +
        listOfNotNull(scrubbed?.slot?.let { it to scrubbed.progress })
    return mapOf(
      "USER:$AMBIENT" to RcNamedValue.FloatValue(if (ambient) 1f else 0f),
      "USER:$INSET_BOTTOM" to RcNamedValue.FloatValue(inset),
      "USER:$MOTION_REDUCED" to
        RcNamedValue.FloatValue(if (reducedMotion || scrubbed != null) 1f else 0f),
    ) +
      slots.map { (slot, value) ->
        "USER:${WatchFaceStates.expandedName(slot)}" to RcNamedValue.FloatValue(value)
      }
  }

  companion object {
    const val AMBIENT = "watchface.ambient"
    const val INSET_BOTTOM = "watchface.inset.bottom"
    const val MOTION_REDUCED = "watchface.motion.reduced"

    /** A media strip's height on a 450 px face: the bottom third. */
    const val MEDIA_STRIP = 150f

    /** How long the simulated media strip stays before the host clears it. */
    const val MEDIA_STRIP_MILLIS = 4_000L

    /** How long a simulated important update holds its slot expanded. */
    const val EXPANDED_MILLIS = 6_000L
  }
}

/**
 * The timeline's scrub: [state] (a layout state id) held at [progress], 0..1. An inset is held at
 * that share of [insetAuthored], the strip its poses are authored for.
 */
internal data class RemoteWatchFaceScrub(
  val state: String,
  val progress: Float,
  val insetAuthored: Float = WatchFaceStates.DEFAULT_INSET_BOTTOM,
) {
  /** The complication slot this expands, or null for the inset. */
  val slot: Int?
    get() = state.removePrefix("complication.").removeSuffix(".expanded").toIntOrNull()
}

/**
 * The simulated host a Preview session shares between every set of controls (each compact tab shows
 * its own): its [host] values and the media strip's pending reset, so a change made in any tab
 * cancels a strip started in another.
 */
internal class RemoteWatchFaceHostState(
  private val scope: CoroutineScope,
  private val stripMillis: Long = RemoteWatchFaceHost.MEDIA_STRIP_MILLIS,
  private val expandedMillis: Long = RemoteWatchFaceHost.EXPANDED_MILLIS,
) {
  var host by mutableStateOf(RemoteWatchFaceHost())
    private set

  private var strip: Job? = null
  private var expansion: Job? = null

  /**
   * Sets [host] as the viewer changed it, keeping a running strip unless the inset changed. Moving
   * the inset releases a scrub: the viewer is driving the host again.
   */
  fun update(next: RemoteWatchFaceHost) {
    if (next.insetBottom != host.insetBottom) {
      strip?.cancel()
      host = next.copy(scrub = null)
      return
    }
    host = next
  }

  /**
   * Holds [state] at [progress] for the timeline: the face shows that exact point of the
   * transition. A strip or an expansion the host was playing stops.
   */
  fun scrub(
    state: String,
    progress: Float,
    insetAuthored: Float = WatchFaceStates.DEFAULT_INSET_BOTTOM,
  ) {
    strip?.cancel()
    expansion?.cancel()
    val scrub = RemoteWatchFaceScrub(state, progress.coerceIn(0f, 1f), insetAuthored)
    host =
      host.copy(
        insetBottom = 0f,
        // A scrubbed slot is kept, cleared, so the player hears its 0 once the scrub lets go.
        expanded =
          host.expanded.mapValues { false } + listOfNotNull(scrub.slot?.let { it to false }),
        scrub = scrub,
      )
  }

  /** Lets the host play again: the face eases back from the scrubbed point to rest. */
  fun stopScrub() {
    host = host.copy(scrub = null)
  }

  /**
   * A media strip: the host claims the bottom third and clears it after a few seconds, as a host
   * sets `watchface.inset.bottom` once and resets it. A second strip restarts the time.
   */
  fun mediaStrip() {
    strip?.cancel()
    host = host.copy(insetBottom = RemoteWatchFaceHost.MEDIA_STRIP, scrub = null)
    strip = scope.launch {
      delay(stripMillis)
      host = host.copy(insetBottom = 0f)
    }
  }

  /**
   * An important update on complication [slot]: the host expands it for a few seconds, then clears
   * it. At most one slot is expanded, as a host's policy keeps it; another clears the first.
   */
  fun expand(slot: Int) {
    expansion?.cancel()
    host = host.copy(expanded = host.expanded.mapValues { false } + (slot to true), scrub = null)
    expansion = scope.launch {
      delay(expandedMillis)
      host = host.copy(expanded = host.expanded + (slot to false))
    }
  }
}

/** [this] design as watchface-remote's node tree, or null when its root is not a `wff/scene`. */
internal fun UiBuilderDocument.remoteWatchFaceTree(): WatchFaceNode? {
  val root = roots.singleOrNull()?.let(nodes::get) ?: return null
  if (root.componentId != WatchFaceXmlExporter.SCENE) return null
  val visiting = mutableSetOf<String>()
  fun build(id: String): WatchFaceNode? {
    val node = nodes[id] ?: return null
    // A node placed twice, or a cycle, is drawn where it is first reached.
    if (!visiting.add(id)) return null
    val properties =
      node.properties.mapNotNull { (name, value) ->
        val text =
          when (value) {
            is JsonObject -> (value["value"] as? JsonPrimitive)?.contentOrNull
            is JsonPrimitive -> value.contentOrNull
            else -> null
          }
        text?.let { name to it }
      }
    return WatchFaceNode(
      id = node.id,
      component = node.componentId,
      properties = properties.toMap(),
      slots = node.slots.mapValues { (_, children) -> children.mapNotNull(::build) },
    )
  }
  return build(root.id)
}

/** Whether [this] design moves anything into a layout state the host drives. */
internal fun UiBuilderDocument.hasLayoutStates(): Boolean =
  nodes.values.any { it.componentId in ADAPTIVE_NODES }

/** The complication slots [this] design may expand, as watchface-remote tells its host. */
internal fun UiBuilderDocument.expandableSlots(): List<Int> =
  remoteWatchFaceTree()?.let { WatchFaceAdaptive.of(it).expandable.map { e -> e.slot } }.orEmpty()

private val ADAPTIVE_NODES = setOf("rc/state-variant", "rc/layout-states", "rc/expandable-slot")

internal const val REMOTE_WATCH_FACE_PREVIEW_TAG = "remote-watch-face-preview"
internal const val REMOTE_WATCH_FACE_CONTROLS_TAG = "remote-watch-face-controls"

/** The face's size in pixels, as the design's scene states it. */
private fun UiBuilderDocument.faceSize(): Int {
  val root = roots.singleOrNull()?.let(nodes::get) ?: return 450
  val width = (root.properties["width"] as? JsonObject)?.get("value") as? JsonPrimitive
  return width?.contentOrNull?.toFloatOrNull()?.roundToInt()?.takeIf { it > 0 } ?: 450
}

/**
 * A Remote Compose watch face design, played as the watch plays it: watchface-remote's
 * `RemoteWatchFaceTree` writes the design as a `.rc` document here, in the browser or on the
 * desktop, and the CMP player plays it with [host]'s named values. A changed value animates inside
 * the document, as on the watch; a changed design is captured again, and the last good frame stays
 * up meanwhile.
 */
@Composable
internal fun RemoteWatchFacePreviewPane(
  document: UiBuilderDocument,
  host: RemoteWatchFaceHost,
  modifier: Modifier = Modifier,
  timeRunning: Boolean = false,
  /** The viewer's Live / Frozen time toggle, as the other Preview panes show it; none when null. */
  onTimeRunningChange: ((Boolean) -> Unit)? = null,
) {
  var played by remember(document.id) { mutableStateOf<ByteArray?>(null) }
  var notes by remember(document.id) { mutableStateOf<List<WatchFaceTreeNote>>(emptyList()) }
  var failure by remember(document.id) { mutableStateOf<String?>(null) }
  val tree = remember(document) { document.remoteWatchFaceTree() }
  val size = remember(document) { document.faceSize() }
  // The face's own bitmaps, as the named bitmaps its parts draw (`watchface.resource.<name>`):
  // embedded in the design, or uploaded and answered by the host. Without them every picture plays
  // as watchface-remote's faint placeholder frame.
  val uploaded = LocalUiBuilderAssetBitmaps.current
  val images =
    remember(document.assets, uploaded) {
      document.assets.keys
        .mapNotNull { key ->
          val bitmap =
            when (val asset = document.resolveAsset(key)) {
              is ResolvedUiBuilderAsset.Embedded -> decodeUiBuilderAssetBitmap(asset.bytes)
              is ResolvedUiBuilderAsset.Uploaded -> uploaded(asset.contentDigest)
              else -> null
            }
          bitmap?.let { WatchFaceData.resource(key) to it }
        }
        .toMap()
    }
  LaunchedEffect(tree, size, images) {
    if (tree == null) {
      failure = "A watch face's root is wff/scene"
      return@LaunchedEffect
    }
    val collected = mutableListOf<WatchFaceTreeNote>()
    runCatching { captureRemoteWatchFace(tree, size, images = images) { collected += it } }
      .onSuccess {
        played = it
        notes = collected.distinct()
        failure = null
      }
      .onFailure { failure = it.message ?: it::class.simpleName ?: "capture failed" }
  }
  // The face's own typefaces (a `<Font family>` naming a font file the design embeds) over the
  // host's, so its text plays in them rather than in the player's default.
  val hostFamilies = LocalUiBuilderFontFamilies.current
  val hostLoaded = hostFamilies.toMap()
  val typefaces =
    remember(document.assets, hostFamilies, hostLoaded) {
      val designFonts =
        document.assets.keys
          .mapNotNull { key ->
            val font = document.resolveAsset(key) as? ResolvedUiBuilderAsset.Embedded
            font
              ?.takeIf { it.mediaType.startsWith("font/") }
              ?.let { fontFamilyOf("$key-${it.contentDigest}", it.bytes) }
              ?.let { key to it }
          }
          .toMap()
      hostTypefaces(hostLoaded + designFonts, hostFamilies::get)
    }
  val namedValues = remember(document.id) { mutableStateMapOf<String, RcNamedValue>() }
  // A variant pane drawn in ambient (the Preview's Interactive & Ambient fan-out) plays ambient
  // whatever the simulated host says.
  val ambientPane = remember(document) { document.isWffAmbient() }
  val desired = (if (ambientPane) host.copy(ambient = true) else host).namedValues()
  SideEffect {
    if (namedValues.toMap() != desired) {
      namedValues.clear()
      namedValues.putAll(desired)
    }
  }
  Column(
    modifier.testTag(REMOTE_WATCH_FACE_PREVIEW_TAG).padding(12.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    if (onTimeRunningChange != null) {
      PreviewTimeToggle(timeRunning, onTimeRunningChange, Modifier.align(Alignment.End))
    }
    BoxWithConstraints(Modifier.weight(1f, fill = false), contentAlignment = Alignment.Center) {
      val side = min(maxWidth, maxHeight)
      val bytes = played
      Box(
        Modifier.size(side).clip(CircleShape).semantics {
          contentDescription = "Watch face preview"
        },
      ) {
        if (bytes != null) {
          ProvidePreviewPlayerTime(document, running = timeRunning) {
            RcComposePlayer(
              bytes,
              Modifier.size(side),
              namedValues = namedValues,
              typefaces = typefaces,
            )
          }
        }
      }
    }
    failure?.let {
      Text(
        "Preview failed: $it",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
      )
    }
    if (notes.isNotEmpty()) {
      Text(
        "${notes.size} part(s) play approximately: " +
          notes.take(3).joinToString("; ") { "${it.nodeId}: ${it.message}" },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

/**
 * The simulated host above an rc-watchface Preview: interactive or ambient, and, for a design with
 * layout states, a media strip that claims the bottom third for a few seconds (as a host sets
 * `watchface.inset.bottom` once and clears it), an inset slider to hold any height, and reduced
 * motion.
 */
@Composable
internal fun RemoteWatchFaceHostControls(
  document: UiBuilderDocument,
  state: RemoteWatchFaceHostState,
  modifier: Modifier = Modifier,
) {
  val layoutStates = remember(document.nodes) { document.hasLayoutStates() }
  val expandable = remember(document.nodes) { document.expandableSlots() }
  val host = state.host
  val onHostChange = state::update
  Row(
    modifier
      .testTag(REMOTE_WATCH_FACE_CONTROLS_TAG)
      .horizontalScroll(rememberScrollState())
      .padding(horizontal = 8.dp, vertical = 4.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
      for ((label, ambient) in listOf("Interactive" to false, "Ambient" to true)) {
        FilterChip(
          selected = host.ambient == ambient,
          onClick = { onHostChange(host.copy(ambient = ambient)) },
          label = { Text(label, style = MaterialTheme.typography.labelMedium) },
          modifier = Modifier.semantics { contentDescription = "Watch face preview mode: $label" },
        )
      }
    }
    if (layoutStates) {
      OutlinedButton(
        onClick = state::mediaStrip,
        modifier = Modifier.semantics { contentDescription = "Simulate a media strip" },
      ) {
        Text("Media strip", style = MaterialTheme.typography.labelMedium)
      }
      for (slot in expandable) {
        OutlinedButton(
          onClick = { state.expand(slot) },
          modifier = Modifier.semantics { contentDescription = "Simulate an update on slot $slot" },
        ) {
          Text("Expand slot $slot", style = MaterialTheme.typography.labelMedium)
        }
      }
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
          "Inset ${host.insetBottom.roundToInt()} px",
          style = MaterialTheme.typography.labelMedium,
        )
        Slider(
          value = host.insetBottom,
          onValueChange = { onHostChange(host.copy(insetBottom = it)) },
          valueRange = 0f..225f,
          modifier = Modifier.width(140.dp).semantics { contentDescription = "Bottom inset" },
        )
      }
      Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text("Reduced motion", style = MaterialTheme.typography.labelMedium)
        Switch(
          checked = host.reducedMotion,
          onCheckedChange = { onHostChange(host.copy(reducedMotion = it)) },
          modifier = Modifier.semantics { contentDescription = "Reduced motion" },
        )
      }
    }
  }
}
