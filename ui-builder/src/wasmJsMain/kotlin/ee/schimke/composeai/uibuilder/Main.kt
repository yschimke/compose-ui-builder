@file:OptIn(
  androidx.compose.material3.ExperimentalMaterial3Api::class,
  androidx.compose.ui.ExperimentalComposeUiApi::class,
  kotlin.js.ExperimentalWasmJsInterop::class,
)

package ee.schimke.composeai.uibuilder

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalAbsoluteTonalElevation
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ComposeViewport
import ee.schimke.composeai.discovery.ComponentRecordFile
import ee.schimke.composeai.uibuilder.canvas.LocalWearWidgetClipContent
import ee.schimke.composeai.uibuilder.canvas.UiBuilderDevicePreset
import ee.schimke.composeai.uibuilder.client.BrowserUiBuilderHttpTransport
import ee.schimke.composeai.uibuilder.client.MonotonicUiBuilderRequestIds
import ee.schimke.composeai.uibuilder.client.UiBuilderHttpRequest
import ee.schimke.composeai.uibuilder.client.UiBuilderHttpResult
import ee.schimke.composeai.uibuilder.client.UiBuilderProtocolHttpClient
import ee.schimke.composeai.uibuilder.client.canonicalDocumentHash
import ee.schimke.composeai.uibuilder.client.toRendererDocument
import ee.schimke.composeai.uibuilder.editor.EditorOverlays
import ee.schimke.composeai.uibuilder.editor.NewDesignLink
import ee.schimke.composeai.uibuilder.editor.ProvideUiBuilderBrand
import ee.schimke.composeai.uibuilder.editor.UiBuilderCanvasInspection
import ee.schimke.composeai.uibuilder.editor.UiBuilderCanvasSurface
import ee.schimke.composeai.uibuilder.editor.UiBuilderEditorState
import ee.schimke.composeai.uibuilder.editor.UiBuilderNativeLive
import ee.schimke.composeai.uibuilder.editor.UiBuilderNativeNodeBounds
import ee.schimke.composeai.uibuilder.editor.UiBuilderNativeRender
import ee.schimke.composeai.uibuilder.editor.UiBuilderWatchFaceStage
import ee.schimke.composeai.uibuilder.editor.UiBuilderWatchFaceStart
import ee.schimke.composeai.uibuilder.editor.WATCH_FACE_NATIVE_PREVIEW_DISABLED
import ee.schimke.composeai.uibuilder.editor.WatchFaceSocket
import ee.schimke.composeai.uibuilder.editor.screenEnvironmentSettings
import ee.schimke.composeai.uibuilder.editor.watchFaceNativePreviewDisabled
import ee.schimke.composeai.uibuilder.editor.watchFaceStartOf
import ee.schimke.composeai.uibuilder.editor.wearWidgetScaffoldSize
import ee.schimke.composeai.uibuilder.export.NEW_DESIGN_ID
import ee.schimke.composeai.uibuilder.export.NewDesignState
import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import ee.schimke.composeai.uibuilder.export.UiBuilderDocumentHome
import ee.schimke.composeai.uibuilder.export.UiBuilderNewDesignSeed
import ee.schimke.composeai.uibuilder.export.UiBuilderReducer
import ee.schimke.composeai.uibuilder.export.WearWidgetHostShape
import ee.schimke.composeai.uibuilder.export.hostSpec
import ee.schimke.composeai.uibuilder.local.CachedLocalText
import ee.schimke.composeai.uibuilder.local.CachingLocalCatalogSource
import ee.schimke.composeai.uibuilder.local.LocalCatalogSource
import ee.schimke.composeai.uibuilder.local.LocalCatalogTemplates
import ee.schimke.composeai.uibuilder.local.LocalDesignStorageException
import ee.schimke.composeai.uibuilder.local.LocalDesignStore
import ee.schimke.composeai.uibuilder.local.LocalSyncResult
import ee.schimke.composeai.uibuilder.local.LocalUiBuilderService
import ee.schimke.composeai.uibuilder.local.isCatalogTemplatePublication
import ee.schimke.composeai.uibuilder.local.localCheckoutRecord
import ee.schimke.composeai.uibuilder.local.localCopyRecord
import ee.schimke.composeai.uibuilder.protocol.CatalogCapabilityV1
import ee.schimke.composeai.uibuilder.protocol.CatalogReferenceV1
import ee.schimke.composeai.uibuilder.protocol.CatalogUpgradePreviewV1
import ee.schimke.composeai.uibuilder.protocol.CatalogsResponseV1
import ee.schimke.composeai.uibuilder.protocol.DesignCommandV1
import ee.schimke.composeai.uibuilder.protocol.DesignDocumentV1
import ee.schimke.composeai.uibuilder.protocol.ErrorResponseV1
import ee.schimke.composeai.uibuilder.renderer.sdk.UiBuilderInspectionCollector
import ee.schimke.composeai.uibuilder.renderer.sdk.UiBuilderInspectionSnapshot
import ee.schimke.composeai.uibuilder.renderer.sdk.UiBuilderPixelBounds
import ee.schimke.composeai.uibuilder.renderer.sdk.UiBuilderUndrawnNode
import ee.schimke.composeai.uibuilder.renderer.sdk.UiBuilderUndrawnNodes
import ee.schimke.composeai.uibuilder.renderer.sdk.bottom
import ee.schimke.composeai.uibuilder.renderer.sdk.right
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.io.encoding.Base64
import kotlin.js.Promise
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.yield
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.skia.Image

/**
 * Let the editor own the right button: suppress the browser's page menu so the editor's layer menu
 * is the only one that opens.
 */
@JsFun(
  """() => {
  const host = document.getElementById('composeApp');
  if (host) host.addEventListener('contextmenu', (event) => event.preventDefault());
}""",
)
private external fun suppressBrowserContextMenu()

fun main() {
  recordStartupMark("kotlin-start")
  // Which nodes a canvas did not draw as themselves, where a harness or an agent driving the page
  // can read them: `globalThis.__uiBuilderUndrawn["<designId>@<revision>"]`.
  UiBuilderUndrawnNodes.listener = { key, nodes ->
    publishUndrawn(
      key,
      Json.encodeToString(ListSerializer(UiBuilderUndrawnNode.serializer()), nodes),
    )
  }
  restoreOpenRouterPageAtBoot()
  stripPageToken()
  val rendererRuntimeId = sandboxRendererRuntimeId()
  if (rendererRuntimeId.isNotEmpty()) {
    // The sandboxed renderer draws into the page through its own runtime, not Compose, and says
    // nothing when it is done; the boot screen would sit on top of it.
    dismissBootScreen()
    MainScope().launch {
      // A document to draw instead of the Jetcaster fixture: a same-origin path, so a coverage gate
      // can put a catalog's own designs through its runtime and read what it did not draw.
      val documentPath = sandboxRendererDocumentPath()
      val fixtureDocument =
        if (documentPath.isNotEmpty()) {
          // Read as the editor reads a `.uid` file: its optional fields, components and
          // collections, not only a fully expanded document.
          UidDesignFiles.decode(fetchText(documentPath))
        } else {
          val fixture =
            Json.parseToJsonElement(fetchText("jetcaster-discover-operations-v1.json")).jsonObject
          UiBuilderReducer.replay(fixture).document
        }
      // The checked-in benchmark carries the placeholder `candidate` pin; this test-only transport
      // fixture gives it the runtime the test shell selected. Production documents arrive pinned.
      val document =
        fixtureDocument.copy(
          catalogPin =
            JsonObject(
              fixtureDocument.catalogPin +
                ("nativeRuntimeId" to kotlinx.serialization.json.JsonPrimitive(rendererRuntimeId)),
            ),
        )
      mountSandboxRenderer(
        rendererRuntimeId,
        inspectionJson.encodeToString(UiBuilderDocument.serializer(), document),
        authoring = documentPath.isNotEmpty(),
      )
    }
    return
  }
  suppressBrowserContextMenu()
  if (!webGlAvailable()) {
    // Where a browser refuses a WebGL context, `ComposeViewport` fails silently in a coroutine; say
    // so in the page instead of leaving it blank.
    dismissBootScreen()
    showWebGlRequiredMessage()
    return
  }
  // Before the first frame: Compose reads the browser's languages lazily, during composition.
  normalizeBrowserLanguages()
  // One registry for the page: the canvas asks it for the family a design names, the typeface
  // picker for the ones it lists, and a family either loads is then there for both.
  val fonts = browserFontRegistry()
  // Register Wear's font before the first frame: the Wear port resolves `roboto-flex` once, so an
  // earlier frame would keep the fallback for the page's life.
  MainScope().launch {
    val liveSession = liveSessionEnabled() && !mcpAppEnabled() && !hostBridgeEnabled()
    // Independent I/O: neither identity nor the local-store mirror needs Compose or font metrics.
    // Start both while the font fetch/registration runs, then preserve their existing consumers.
    val identity =
      if (liveSession)
        async {
          recordStartupMark("identity-start")
          resolveServerIdentity().also { recordStartupMark("identity-ready") }
        }
      else null
    val storage =
      if (liveSession)
        async {
          BrowserLocalStorageBackend.hydrate()
          recordStartupMark("storage-ready")
        }
      else null
    bootPhase("Preparing fonts")
    fonts.registerWearDeviceFonts()
    recordStartupMark("fonts-ready")
    // Browser-kept designs live in IndexedDB (async only); load them into memory once so later
    // reads are synchronous. Only the live session keeps designs.
    storage?.await()
    if (!liveSession) recordStartupMark("storage-ready")
    // A page OpenRouter's sign-in returned to: start trading the code for a key beside startup;
    // the guidelines panel awaits it, so a slow exchange never holds the editor up.
    if (liveSession) {
      startOpenRouterSignInAtBoot(this)
    }
    bootPhase("Starting the editor")
    recordStartupMark("compose-start")
    ComposeViewport(viewportContainerId = "composeApp") {
      ProvideUiBuilderFonts(fonts) {
        ProvideBrowserViewportInsets {
          when {
            mcpAppEnabled() -> McpAppHostApp()
            hostBridgeEnabled() -> HostBridgeApp()
            liveSession ->
              ProvideUiBuilderBrand(uiBuilderBrand, openHome = { navigateTo(it) }) {
                LiveSessionApp(checkNotNull(identity))
              }
            else -> VisualFixtureApp(captureMode())
          }
        }
      }
    }
  }
}

/**
 * Makes `navigator.languages` something `Intl.Locale` accepts, before Compose reads it.
 *
 * Compose's `Locale.current` throws a `RangeError` on non-BCP-47 tags such as `en-US@posix` (from
 * `LANG=C.UTF-8`), stopping the editor at boot. Each tag is repaired (`en_GB.UTF-8` becomes
 * `en-GB`) or dropped, and an empty list becomes `en-US`. Valid tags are left as-is.
 */
@JsFun(
  """() => {
  const valid = (tag) => {
    try {
      return new Intl.Locale(tag).toString();
    } catch (e) {
      return null;
    }
  };
  const reported = Array.from(navigator.languages || [navigator.language]).filter(Boolean);
  if (reported.length > 0 && reported.every((tag) => valid(tag) !== null)) return;
  const usable = [];
  for (const tag of reported) {
    const repaired = valid(String(tag).split('@')[0].split('.')[0].replace(/_/g, '-'));
    if (repaired && !usable.includes(repaired)) usable.push(repaired);
  }
  if (usable.length === 0) usable.push('en-US');
  console.warn('ui-builder: browser languages ' + JSON.stringify(reported) + ' are not BCP 47; using ' + JSON.stringify(usable));
  Object.defineProperty(navigator, 'languages', { configurable: true, get: () => Object.freeze([...usable]) });
  Object.defineProperty(navigator, 'language', { configurable: true, get: () => usable[0] });
}""",
)
private external fun normalizeBrowserLanguages()

/**
 * Whether this browser will give Skiko a WebGL context, asked before Compose starts. Tries `webgl2`
 * then `webgl`; either is enough.
 */
@JsFun(
  """() => {
  try {
    const canvas = document.createElement('canvas');
    return !!(canvas.getContext('webgl2') || canvas.getContext('webgl'));
  } catch (e) {
    return false;
  }
}""",
)
private external fun webGlAvailable(): Boolean

/**
 * The message a browser without WebGL gets, in the container Compose would have drawn into. Plain
 * DOM, since Compose is what cannot start.
 */
@JsFun(
  """() => {
  const host = document.getElementById('composeApp');
  console.error('compose-ui-builder: no WebGL context; the editor cannot start.');
  if (!host) return;
  host.innerHTML =
    '<div style="font: 14px system-ui, -apple-system, sans-serif; color: #E6E1E5; background: #1C1B1F; padding: 24px; min-height: 100%; box-sizing: border-box;">' +
    '<h1 style="font-size: 18px; margin: 0 0 10px;">This browser cannot draw the editor</h1>' +
    '<p style="margin: 0 0 12px; max-width: 44em;">The Compose UI builder renders through WebGL, and this browser did not provide a WebGL context — so the editor would be a blank page.</p>' +
    '<p style="margin: 0 0 4px; max-width: 44em;">Usually one of these:</p>' +
    '<ul style="margin: 0 0 12px; padding-left: 1.2em; max-width: 44em;">' +
    '<li>hardware acceleration is off — check the browser&rsquo;s system settings, then restart it</li>' +
    '<li>the GPU is blocklisted — the browser&rsquo;s GPU page says why</li>' +
    '<li>the browser is in software rendering, as a remote or headless session often is</li>' +
    '</ul>' +
    '<p style="margin: 0; max-width: 44em;">The design is fine: this URL opens in a browser with WebGL, and <code>compose-preview-server design render</code> draws the same design without a browser.</p>' +
    '</div>';
}""",
)
private external fun showWebGlRequiredMessage()

@JsFun(
  """() => {
    const value = new URLSearchParams(globalThis.location.search).get('rendererRuntimeId') || '';
    if (value && (!/^[A-Za-z0-9._-]+$/.test(value) || value === 'latest' || value === 'current')) {
      throw new Error('rendererRuntimeId must be an exact safe runtime id');
    }
    return value;
  }""",
)
private external fun sandboxRendererRuntimeId(): String

/** `?rendererDocument=`, a same-origin path only; anything else is ignored. */
@JsFun(
  """() => {
    const value = new URLSearchParams(globalThis.location.search).get('rendererDocument') || '';
    return /^\/[A-Za-z0-9._\/-]+$/.test(value) && !value.split('/').includes('..') ? value : '';
  }""",
)
private external fun sandboxRendererDocumentPath(): String

@Composable
internal fun CatalogRuntimeCanvas(
  document: UiBuilderDocument,
  surface: UiBuilderCanvasSurface,
  selectedNodeId: String?,
  selectionEnabled: Boolean,
  onNodeSelected: (String) -> Unit,
  onInspectionSnapshot: (UiBuilderCanvasInspection) -> Unit,
) {
  val runtimeId = document.catalogPin["nativeRuntimeId"]?.jsonPrimitive?.contentOrNull.orEmpty()
  val clipRadiusDp =
    if (LocalWearWidgetClipContent.current) {
      val shape =
        WearWidgetHostShape.fromId(
          document.environment[WearWidgetHostShape.ENVIRONMENT_KEY]?.jsonPrimitive?.contentOrNull,
        )
      document.wearWidgetScaffoldSize()?.hostSpec(shape)?.cornerRadiusDp ?: 0f
    } else 0f
  val surfaceId = remember { nextCatalogRuntimeSurfaceId() }
  // The runtime gets only the document and can't fetch uploaded pictures from its sandbox, so the
  // editor's fetched ones travel inside it.
  //
  // `home` is stripped: it is export provenance, and older runtimes decode strictly and reject it.
  //
  // Builder templates the runtime doesn't ship are resolved into components it does (see
  // [forCatalogRuntime]).
  val runtimeDocument =
    document
      .forCatalogRuntime()
      .withInlinedUploadedAssets(LocalUiBuilderAssetBytes.current)
      .copy(home = null)
  var lastInspection by remember(surfaceId) { mutableStateOf("") }
  var runtimeSnapshot by remember(surfaceId) { mutableStateOf<UiBuilderInspectionSnapshot?>(null) }
  var coordinates by remember(surfaceId) { mutableStateOf<LayoutCoordinates?>(null) }
  // Where the surface sits and its drawn size, in window pixels. Zoom scales the runtime's frame
  // without re-rendering, so the snapshot must be re-mapped.
  var placement by remember(surfaceId) { mutableStateOf<Rect?>(null) }
  // Compose's window coordinates are canvas pixels and the host `div` is placed in CSS pixels. On
  // a display whose `devicePixelRatio` is not 1 the two differ by exactly this density.
  val pixelsPerCssPixel = LocalDensity.current.density
  // Read in composition so opening or closing an editor menu recomposes this and re-stacks the
  // surface: a device frame sits above the canvas to take the pointer, which would bury the menu.
  val editorOverlayOpen = EditorOverlays.anyOpen
  // Fill for areas the design leaves uncovered (rounded widget corners, round hosts): the frame and
  // runtime are transparent there and the punched hole would show the page's white.
  val backdropColor =
    MaterialTheme.colorScheme
      .surfaceColorAtElevation(LocalAbsoluteTonalElevation.current)
      .toCssColor()
  // What the runtime announced in `initialized`: the editor sends a `revealNode` or a sideways
  // unroll only to a runtime that listed it.
  // Per runtime: a surface that moves to another catalog's runtime starts with none.
  var capabilities by remember(surfaceId, runtimeId) { mutableStateOf(emptySet<String>()) }
  val documentJson =
    remember(runtimeDocument) {
      inspectionJson.encodeToString(UiBuilderDocument.serializer(), runtimeDocument)
    }
  // Why the runtime drew nothing, or empty while it has not refused; shown in the pane.
  var runtimeError by remember(surfaceId) { mutableStateOf("") }
  var lastUndrawn by remember(surfaceId) { mutableStateOf("") }
  LaunchedEffect(surfaceId, runtimeId, document.revision) {
    lastInspection = ""
    lastUndrawn = ""
    // Keep listening while this revision is on screen: actions like reveal or wheel move the
    // runtime's lists, and only its replies tell the editor where rows went.
    while (true) {
      capabilities =
        readCatalogRuntimeCapabilities(surfaceId).split(',').filter { it.isNotBlank() }.toSet()
      runtimeError = readCatalogRuntimeError(surfaceId)
      // What the runtime did not draw, the whole list for its generation: replaces what an earlier
      // reply said, so a node that is drawn again stops being reported.
      val undrawn = readCatalogRuntimeUndrawn(surfaceId)
      if (undrawn.isNotEmpty() && undrawn != lastUndrawn) {
        lastUndrawn = undrawn
        runCatching { inspectionJson.decodeFromString(RuntimeUndrawn.serializer(), undrawn) }
          .getOrNull()
          ?.let { UiBuilderUndrawnNodes.replace(it.key, it.nodes) }
      }
      val encoded = readCatalogRuntimeInspection(surfaceId)
      if (encoded.isNotEmpty() && encoded != lastInspection) {
        lastInspection = encoded
        runCatching {
          inspectionJson.decodeFromString(UiBuilderInspectionSnapshot.serializer(), encoded)
        }
          .getOrNull()
          ?.takeIf { it.documentId == document.id && it.documentRevision == document.revision }
        // Only the nodes the designer placed: see [authoredIn].
        ?.let { runtimeSnapshot = it.authoredIn(document) }
      }
      delay(100)
    }
  }
  // Re-map into the editor whenever the snapshot or the placement (zoom/scroll) changes, so
  // overlays stay on the design.
  LaunchedEffect(runtimeSnapshot, placement, capabilities) {
    val snapshot = runtimeSnapshot ?: return@LaunchedEffect
    val current = coordinates?.takeIf { it.isAttached } ?: return@LaunchedEffect
    onInspectionSnapshot(
      UiBuilderCanvasInspection(snapshot, snapshot.inEditorCoordinates(current), capabilities),
    )
  }
  DisposableEffect(surfaceId) {
    installCatalogRuntimePool()
    mountCatalogRuntimeSurface(surfaceId)
    onDispose { disposeCatalogRuntimeSurface(surfaceId) }
  }
  SideEffect {
    mountCatalogRuntimeSurface(surfaceId)
    coordinates?.let { nextCoordinates ->
      positionCatalogRuntimeSurface(
        surfaceId,
        nextCoordinates,
        pixelsPerCssPixel,
        surface.positionVersion,
      )
    }
    updateCatalogRuntimeSurface(
      surfaceId = surfaceId,
      runtimeId = runtimeId,
      documentJson = documentJson,
      widthDp = surface.widthDp,
      heightDp = surface.heightDp,
      density = surface.density,
      mode = surface.mode.name.lowercase().replace('_', '-'),
      selectedNodeId = selectedNodeId.orEmpty(),
      selectionEnabled = selectionEnabled,
      editorOverlayOpen = editorOverlayOpen,
      backdropColor = backdropColor,
      clipRadiusDp = clipRadiusDp,
      interactive = surface.interactive,
      revealNodeId = surface.revealNodeId.orEmpty(),
      scrollNodeId = surface.scroll?.nodeId.orEmpty(),
      scrollDeltaY = surface.scroll?.deltaY ?: 0f,
      scrollSequence = surface.scroll?.sequence ?: 0,
    )
  }
  Box(
    Modifier.fillMaxSize()
      // Catalog pixels live in the DOM layer immediately below Compose. Punch out only their exact
      // rectangle; editor-owned Compose overlays are later siblings and remain above the runtime.
      .drawWithContent {
        if (runtimeError.isEmpty()) {
          if (clipRadiusDp > 0f && surface.widthDp > 0f) {
            val radius = clipRadiusDp * size.width / surface.widthDp
            drawRoundRect(
              Color.Transparent,
              cornerRadius = CornerRadius(radius),
              blendMode = BlendMode.Clear,
            )
          } else drawRect(Color.Transparent, blendMode = BlendMode.Clear)
        }
        drawContent()
      }
      .onGloballyPositioned { nextCoordinates ->
        coordinates = nextCoordinates
        placement =
          Rect(
            nextCoordinates.localToWindow(Offset.Zero),
            nextCoordinates.localToWindow(
              Offset(nextCoordinates.size.width.toFloat(), nextCoordinates.size.height.toFloat()),
            ),
          )
        positionCatalogRuntimeSurface(
          surfaceId,
          nextCoordinates,
          pixelsPerCssPixel,
          surface.positionVersion,
        )
      },
    contentAlignment = Alignment.Center,
  ) {
    if (runtimeError.isNotEmpty()) {
      Text(
        "The catalog runtime could not draw this design: $runtimeError",
        modifier = Modifier.padding(16.dp),
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodySmall,
      )
    }
  }
}

/**
 * Places the runtime's host `div` under the hole [CatalogRuntimeCanvas] punches in the canvas.
 * Compose reports canvas pixels; the `div` uses CSS pixels, so every edge is divided by
 * [pixelsPerCssPixel].
 */
private fun positionCatalogRuntimeSurface(
  surfaceId: String,
  coordinates: LayoutCoordinates,
  pixelsPerCssPixel: Float,
  positionVersion: Int,
) {
  val scale = pixelsPerCssPixel.takeIf { it > 0f } ?: 1f
  val visible = coordinates.boundsInWindow()
  val corners =
    listOf(
      coordinates.localToWindow(Offset.Zero),
      coordinates.localToWindow(Offset(coordinates.size.width.toFloat(), 0f)),
      coordinates.localToWindow(Offset(0f, coordinates.size.height.toFloat())),
      coordinates.localToWindow(
        Offset(coordinates.size.width.toFloat(), coordinates.size.height.toFloat()),
      ),
    )
  val full =
    Rect(
      left = corners.minOf { it.x },
      top = corners.minOf { it.y },
      right = corners.maxOf { it.x },
      bottom = corners.maxOf { it.y },
    )
  positionCatalogRuntimeSurface(
    surfaceId,
    full.left / scale,
    full.top / scale,
    full.width / scale,
    full.height / scale,
    visible.left / scale,
    visible.top / scale,
    visible.right / scale,
    visible.bottom / scale,
    positionVersion,
  )
}

private fun UiBuilderInspectionSnapshot.inEditorCoordinates(
  coordinates: LayoutCoordinates,
): UiBuilderInspectionSnapshot {
  val origin = coordinates.positionInRoot()
  val unit = coordinates.localToRoot(Offset(1f, 1f)) - coordinates.localToRoot(Offset.Zero)
  fun UiBuilderPixelBounds.shifted() =
    copy(
      x = origin.x + x * unit.x,
      y = origin.y + y * unit.y,
      width = width * unit.x,
      height = height * unit.y,
    )
  return copy(
    nodes = nodes.map { node -> node.copy(bounds = node.bounds?.shifted()) },
    slots = slots.map { slot -> slot.copy(bounds = slot.bounds?.shifted()) },
  )
}

@JsFun(
  """() => {
    const next = (globalThis.__uiBuilderCatalogRuntimeSurfaceSequence || 0) + 1;
    globalThis.__uiBuilderCatalogRuntimeSurfaceSequence = next;
    return 'ui-builder-catalog-runtime-' + next;
  }""",
)
private external fun nextCatalogRuntimeSurfaceId(): String

/**
 * Live catalog runtimes whose surface left composition, kept for the next surface that wants one.
 *
 * Switching device would otherwise cold-boot the whole Wasm runtime (manifest, iframe, handshake)
 * each time. An iframe moved in the DOM reloads, so the host is parked hidden in place and adopted
 * by the next surface with the same runtime and composition key, then resized and re-rendered.
 *
 * Bounded, because each is a whole runtime: two per key, and none older than two minutes.
 */
@JsFun(
  """() => {
    if (globalThis.__uiBuilderRuntimePool) return;
    const parked = [];
    const evict = (entry) => {
      const index = parked.indexOf(entry);
      if (index >= 0) parked.splice(index, 1);
      clearTimeout(entry.timer);
      entry.host.__uiBuilderCatalogRuntime?.dispose();
      entry.host.remove();
    };
    globalThis.__uiBuilderRuntimePool = {
      maxPerKey: 2,
      ttlMs: 120000,
      size: () => parked.length,
      park(host) {
        const controller = host.__uiBuilderCatalogRuntime;
        if (!controller || controller.disposed) return false;
        const key = controller.runtimeId + '|' + controller.compositionKey;
        host.removeAttribute('id');
        host.style.visibility = 'hidden';
        host.style.pointerEvents = 'none';
        const entry = { host, key, timer: 0 };
        entry.timer = setTimeout(() => evict(entry), this.ttlMs);
        parked.push(entry);
        const sameKey = parked.filter((other) => other.key === key);
        while (sameKey.length > this.maxPerKey) evict(sameKey.shift());
        return true;
      },
      // The parked host for [key], taking [fresh]'s id and place on screen; null when none is.
      adopt(key, fresh) {
        const index = parked.findIndex((entry) => entry.key === key &&
          !entry.host.__uiBuilderCatalogRuntime?.disposed);
        if (index < 0) return null;
        const [entry] = parked.splice(index, 1);
        clearTimeout(entry.timer);
        const host = entry.host;
        host.style.cssText = fresh.style.cssText;
        host.id = fresh.id;
        fresh.remove();
        return host;
      },
    };
  }""",
)
private external fun installCatalogRuntimePool()

private fun mountCatalogRuntimeSurface(surfaceId: String): Unit =
  js(
    """(function () {
      if (document.getElementById(surfaceId)) return;
      const host = document.createElement('div');
      host.id = surfaceId;
      const app = document.getElementById('composeApp');
      if (app) {
        app.style.position = app.style.position || 'relative';
        app.style.zIndex = '1';
      }
      host.style.cssText = 'position:fixed;overflow:hidden;z-index:0;pointer-events:none';
      document.body.append(host);
    })()""",
  )

private fun positionCatalogRuntimeSurface(
  surfaceId: String,
  left: Float,
  top: Float,
  width: Float,
  height: Float,
  visibleLeft: Float,
  visibleTop: Float,
  visibleRight: Float,
  visibleBottom: Float,
  positionVersion: Int,
): Unit =
  js(
    """(function () {
      const host = document.getElementById(surfaceId);
      if (!host) return;
      host.style.left = left + 'px';
      host.style.top = top + 'px';
      host.style.width = Math.max(0, width) + 'px';
      host.style.height = Math.max(0, height) + 'px';
      host.style.borderRadius = ((host.__uiBuilderClipRadiusRatio || 0) * Math.max(0, width)) + 'px';
      const insetTop = Math.max(0, visibleTop - top);
      const insetRight = Math.max(0, left + width - visibleRight);
      const insetBottom = Math.max(0, top + height - visibleBottom);
      const insetLeft = Math.max(0, visibleLeft - left);
      host.style.clipPath = 'inset(' + insetTop + 'px ' + insetRight + 'px ' +
        insetBottom + 'px ' + insetLeft + 'px)';
      const controller = host.__uiBuilderCatalogRuntime;
      if (controller?.frame) {
        controller.frame.style.transform = 'scale(' +
          (Math.max(0, width) / controller.frameWidth) + ',' +
          (Math.max(0, height) / controller.frameHeight) + ')';
      }
    })()""",
  )

private fun updateCatalogRuntimeSurface(
  surfaceId: String,
  runtimeId: String,
  documentJson: String,
  widthDp: Float,
  heightDp: Float,
  density: Float,
  mode: String,
  selectedNodeId: String,
  selectionEnabled: Boolean,
  editorOverlayOpen: Boolean,
  backdropColor: String,
  clipRadiusDp: Float,
  interactive: Boolean,
  revealNodeId: String,
  scrollNodeId: String,
  scrollDeltaY: Float,
  scrollSequence: Int,
): Unit =
  js(
    """(function () {
      const host = document.getElementById(surfaceId);
      if (!host) return;
      // A device frame is interactive, so it sits above the canvas (z 20) and takes the pointer —
      // except while an editor menu or dialog is open, which Compose draws inside that canvas.
      // Then it drops beneath (z 0, no pointer): the hole the canvas punched keeps it visible, and
      // the menu is painted over it. Applied before the early returns so a re-stack alone works.
      // The editing canvas's device view is a device frame that is NOT interactive: a click there
      // selects, so the editor keeps the pointer and hands the runtime its wheel as an action.
      const raised = mode === 'device' && interactive && !editorOverlayOpen;
      host.style.pointerEvents = raised ? 'auto' : 'none';
      host.style.zIndex = raised ? '20' : '0';
      host.style.background = backdropColor;
      // The catalog runs in an iframe below the Compose canvas. Clip the DOM host too: a Compose
      // clip alone cannot affect the iframe. CSS clamps large radii to the frame's dimensions.
      host.__uiBuilderClipRadiusRatio = clipRadiusDp > 0 && widthDp > 0 ? clipRadiusDp / widthDp : 0;
      host.style.borderRadius = (host.__uiBuilderClipRadiusRatio * host.clientWidth) + 'px';
      if (!runtimeId || !/^[A-Za-z0-9._-]+$/.test(runtimeId) ||
          runtimeId === 'latest' || runtimeId === 'current') {
        host.textContent = 'This design has no compatible pinned catalog runtime.';
        return;
      }
      const render = {
        documentJson, widthDp, heightDp, density, mode, selectedNodeId, selectionEnabled,
        revealNodeId, scrollNodeId, scrollDeltaY, scrollSequence,
      };
      // What the frame is BUILT for: its density and surface mode are fixed when it is created.
      // Neither the document nor the size is part of it. An edit used to change this key, so every
      // edit tore the frame down and cold-booted the catalog's whole Wasm runtime again -- a blank
      // pane for as long as that took -- when a live frame takes the new document in one message.
      // The size did the same: an unrolled design's height follows its content, so a font arriving
      // or a text growing a line rebooted the runtime too, and a live frame is resized in place,
      // since the runtime lays out at the size each render request names. The device pixel ratio
      // stays: the frame's CSS size is derived from it, and browser zoom changes it.
      const pixelRatio = globalThis.devicePixelRatio || 1;
      const compositionKey = density + '|' + mode + '|' + pixelRatio;
      let controller = host.__uiBuilderCatalogRuntime;
      // A new surface takes a live runtime a departed one parked, rather than booting its own.
      if (!controller) {
        const adopted = globalThis.__uiBuilderRuntimePool?.adopt(
          runtimeId + '|' + compositionKey, host);
        if (adopted) {
          controller = adopted.__uiBuilderCatalogRuntime;
          controller.adopted();
          // Sized for the host it left; resize() returns early when only the host changed.
          controller.frame.style.transform = 'scale(' +
            (adopted.clientWidth / controller.frameWidth) + ',' +
            (adopted.clientHeight / controller.frameHeight) + ')';
        }
      }
      if (controller && !controller.disposed && controller.runtimeId === runtimeId &&
          controller.compositionKey === compositionKey) {
        controller.resize(widthDp, heightDp);
        controller.render = render;
        controller.renderLatest();
        controller.drawOverlay();
        controller.sendActions();
        return;
      }
      if (controller) controller.dispose();
      host.replaceChildren();
      // Until the new runtime announces its own: the last runtime's must not gate this one.
      delete host.__uiBuilderCapabilities;
      const root = '/ui-builder/runtime/' + encodeURIComponent(runtimeId) + '/';
      globalThis.composeUiBuilderBoot?.mark?.('renderer-requested');
      const frame = document.createElement('iframe');
      frame.title = 'Pinned catalog design renderer';
      frame.sandbox = 'allow-scripts';
      frame.style.cssText = 'position:absolute;top:0;left:0;border:0;background:transparent;' +
        'transform-origin:top left';
      const overlay = document.createElement('div');
      overlay.setAttribute('aria-label', 'Editor selection overlay');
      overlay.style.cssText = 'position:absolute;inset:0;z-index:1;overflow:hidden';
      host.append(frame, overlay);
      let sequence = 0;
      let initialized = false;
      let initializing = null;
      let manifest = null;
      let lastRenderKey = '';
      let latestRenderRequestId = null;
      // The document revision the runtime has finished drawing, which is the only one an action
      // may name; null while a newer render is in flight.
      let renderedRef = null;
      let capabilities = [];
      let lastRevealed = '';
      let lastScrollSequence = 0;
      const pending = new Map();
      controller = {
        runtimeId,
        compositionKey,
        frame,
        frameWidth: 0,
        frameHeight: 0,
        render,
        disposed: false,
        // The runtime lays out in DEVICE pixels, like any Compose canvas: a frame whose CSS size
        // was the native size drew the design into 1/devicePixelRatio of itself, the top-left 38%
        // on a 2.625x phone and white beyond. Sized at native / ratio CSS pixels, its device
        // pixels are the native ones, which is also what its inspection bounds are reported in.
        resize(nextWidthDp, nextHeightDp) {
          const width = Math.max(1, nextWidthDp * density) / pixelRatio;
          const height = Math.max(1, nextHeightDp * density) / pixelRatio;
          if (width === this.frameWidth && height === this.frameHeight) return;
          this.frameWidth = width;
          this.frameHeight = height;
          frame.style.width = width + 'px';
          frame.style.height = height + 'px';
          frame.style.transform = 'scale(' + (host.clientWidth / width) + ',' +
            (host.clientHeight / height) + ')';
        },
        request(type, payload) {
          if (!manifest || !frame.contentWindow) return;
          const requestId = surfaceId + '-' + (++sequence);
          const body = type === 'renderDocument' ? payload.document : null;
          const action = type === 'dispatchAction' ? payload : null;
          // A newer render replaces one still waiting: the frame may conflate them and answer only
          // the last, and a long-lived frame must not keep every superseded request.
          if (type === 'renderDocument') {
            for (const [id, entry] of pending) if (entry.type === 'renderDocument') pending.delete(id);
          }
          pending.set(requestId, {
            type,
            documentId: body?.id ?? action?.documentId,
            documentRevision: body?.revision ?? action?.documentRevision,
          });
          frame.contentWindow.postMessage(JSON.stringify({
            schema: 'compose-ui-builder-renderer/v' + manifest.protocolVersion,
            protocolVersion: manifest.protocolVersion,
            runtimeId,
            requestId,
            type,
            payload: payload || {},
          }), '*');
          return requestId;
        },
        renderLatest() {
          if (!initialized || this.disposed) return;
          const current = this.render;
          const key = current.documentJson + '|' + current.widthDp + '|' +
            current.heightDp + '|' + current.density;
          if (key === lastRenderKey) return;
          lastRenderKey = key;
          renderedRef = null;
          delete host.__uiBuilderInspection;
          delete host.__uiBuilderInspectionJson;
          const parsed = JSON.parse(current.documentJson);
          const payload = manifest.protocolVersion === 1 ? { document: parsed } : {
            document: parsed,
            surface: {
              mode: current.mode,
              widthDp: Math.max(1, current.widthDp),
              heightDp: Math.max(1, current.heightDp),
              density: Math.max(0.01, current.density),
              surfaceId,
            },
          };
          latestRenderRequestId = this.request('renderDocument', payload);
        },
        // The selection to reveal and the wheel to pass on, each sent once. A reveal only to a runtime
        // that announced `revealNode`: an older one refuses the kind, and its lists stay put.
        sendActions() {
          if (!initialized || this.disposed || !renderedRef) return;
          const current = this.render;
          const target = current.revealNodeId || '';
          if (capabilities.includes('revealNode') && target !== lastRevealed) {
            lastRevealed = target;
            if (target) this.request('dispatchAction', {
              documentId: renderedRef.documentId,
              documentRevision: renderedRef.documentRevision,
              nodeId: target,
              kind: 'revealNode',
            });
          }
          const delta = Number(current.scrollDeltaY);
          if (current.scrollSequence > lastScrollSequence && current.scrollNodeId &&
              Number.isFinite(delta) && delta !== 0) {
            lastScrollSequence = current.scrollSequence;
            this.request('dispatchAction', {
              documentId: renderedRef.documentId,
              documentRevision: renderedRef.documentRevision,
              nodeId: current.scrollNodeId,
              kind: 'scrollBy',
              deltaX: 0,
              deltaY: Math.max(-100000, Math.min(100000, delta)),
            });
          }
        },
        drawOverlay() {
          overlay.replaceChildren();
          overlay.style.pointerEvents = 'none';
          const inspection = host.__uiBuilderInspection;
          if (!inspection || !this.render.selectionEnabled) return;
          const scaleX = host.clientWidth / (this.render.widthDp * this.render.density);
          const scaleY = host.clientHeight / (this.render.heightDp * this.render.density);
          for (const node of inspection.nodes) {
            if (!node.bounds || node.nodeId !== this.render.selectedNodeId) continue;
            const marker = document.createElement('div');
            marker.dataset.nodeId = node.nodeId;
            marker.style.cssText = 'position:absolute;box-sizing:border-box;border:2px solid #6750a4;pointer-events:none';
            marker.style.left = (node.bounds.x * scaleX) + 'px';
            marker.style.top = (node.bounds.y * scaleY) + 'px';
            marker.style.width = (node.bounds.width * scaleX) + 'px';
            marker.style.height = (node.bounds.height * scaleY) + 'px';
            overlay.append(marker);
          }
        },
        // Taken over by a new surface. Its wheel sequence starts again at one and it has
        // revealed nothing yet, so what this frame already sent for the last surface must not
        // swallow what the new one sends: a retained sequence dropped the first wheels after a
        // remount, as each was no greater than the last surface's count.
        adopted() {
          lastScrollSequence = 0;
          lastRevealed = '';
        },
        dispose() {
          this.disposed = true;
          if (initializing !== null) clearInterval(initializing);
          removeEventListener('message', onMessage);
          pending.clear();
          frame.remove();
          overlay.remove();
        },
      };
      controller.resize(widthDp, heightDp);
      host.__uiBuilderCatalogRuntime = controller;
      const finiteBound = (value) => Number.isFinite(value) && Math.abs(value) <= 1000000;
      const validBounds = (bounds) => bounds == null || (
        finiteBound(bounds.x) && finiteBound(bounds.y) &&
        finiteBound(bounds.width) && finiteBound(bounds.height) &&
        bounds.width >= 0 && bounds.height >= 0
      );
      const validInspection = (inspection, expected) => {
        if (!inspection || inspection.schema !== 'compose-ui-builder-inspection/v1' ||
            inspection.documentId !== expected.documentId ||
            inspection.documentRevision !== expected.documentRevision ||
            inspection.coordinateSpace !== 'root-render-pixels' ||
            inspection.coordinatePrecision !== '1/64px' ||
            !Array.isArray(inspection.nodes) || inspection.nodes.length > 10000 ||
            !Array.isArray(inspection.slots) || inspection.slots.length > 20000) return false;
        return inspection.nodes.every((node) => node && typeof node.nodeId === 'string' &&
          node.nodeId && validBounds(node.bounds));
      };
      const onMessage = (event) => {
        if (controller.disposed || event.source !== frame.contentWindow ||
            event.origin !== 'null' || typeof event.data !== 'string') return;
        // The runtime's whole list of nodes it did not draw for this generation, beside the
        // inspection (absent from runtimes that predate it). Kotlin reads it like the inspection.
        const keepUndrawn = (payload) => {
          if (Array.isArray(payload?.undrawn)) {
            host.__uiBuilderUndrawnJson = JSON.stringify({
              key: payload.inspection.generation.key,
              nodes: payload.undrawn,
            });
          }
        };
        let message;
        try { message = JSON.parse(event.data); } catch { return; }
        if (!manifest || message.schema !== 'compose-ui-builder-renderer/v' + manifest.protocolVersion ||
            message.protocolVersion !== manifest.protocolVersion ||
            message.runtimeId !== runtimeId) return;
        if (message.type === 'inspectionUpdated') {
          // The drawn render's layout after it changed — a font that arrived after the first frame
          // reflowed the text taller. The frame was sized from the `rendered` reply alone, so
          // without this whatever the reflow pushed down stayed cut off. Only for the render on
          // screen: an update for one already replaced is a picture of the wrong document.
          if (message.requestId !== latestRenderRequestId || !renderedRef ||
              !validInspection(message.payload?.inspection, renderedRef)) return;
          host.__uiBuilderInspection = message.payload.inspection;
          host.__uiBuilderInspectionJson = JSON.stringify(message.payload.inspection);
          keepUndrawn(message.payload);
          controller.drawOverlay();
          return;
        }
        if (!pending.has(message.requestId)) return;
        const expected = pending.get(message.requestId);
        const expectedType = {
          initialize: 'initialized',
          renderDocument: 'rendered',
          dispatchAction: 'actionDispatched',
        }[expected.type];
        if (message.type !== 'error' && message.type !== expectedType) return;
        if ((message.type === 'rendered' || message.type === 'actionDispatched') &&
            !validInspection(message.payload?.inspection, expected)) return;
        pending.delete(message.requestId);
        if (message.type === 'initialized') {
          globalThis.composeUiBuilderBoot?.mark?.('renderer-ready');
          initialized = true;
          const listed = message.payload?.capabilities;
          capabilities = Array.isArray(listed)
            ? listed.filter((value) => typeof value === 'string' && /^[A-Za-z0-9._-]+$/.test(value))
            : [];
          host.__uiBuilderCapabilities = capabilities.join(',');
          if (initializing !== null) clearInterval(initializing);
          controller.renderLatest();
        } else if (message.type === 'rendered') {
          // Edits now reach one live frame back to back; an answer for a revision already replaced
          // must not put its selection bounds over the newer drawing.
          if (message.requestId !== latestRenderRequestId) return;
          globalThis.composeUiBuilderBoot?.mark?.('preview-rendered');
          host.__uiBuilderInspection = message.payload.inspection;
          host.__uiBuilderInspectionJson = JSON.stringify(message.payload.inspection);
          keepUndrawn(message.payload);
          delete host.__uiBuilderRuntimeError;
          renderedRef = { documentId: expected.documentId, documentRevision: expected.documentRevision };
          controller.drawOverlay();
          controller.sendActions();
        } else if (message.type === 'actionDispatched') {
          // Where the rows went after a reveal or a wheel — unless a newer render has since begun.
          if (!renderedRef || renderedRef.documentId !== expected.documentId ||
              renderedRef.documentRevision !== expected.documentRevision) return;
          host.__uiBuilderInspection = message.payload.inspection;
          host.__uiBuilderInspectionJson = JSON.stringify(message.payload.inspection);
          keepUndrawn(message.payload);
          controller.drawOverlay();
        } else if (message.type === 'error' && expected.type !== 'dispatchAction') {
          // Only a refused initialize or render leaves the pane blank; a refused reveal or wheel
          // leaves the last drawing standing, and must not paint over it.
          host.__uiBuilderRuntimeError = message.payload;
        }
      };
      addEventListener('message', onMessage);
      fetch(root + 'runtime-manifest.json', {
        credentials: 'same-origin', headers: { Accept: 'application/json' },
      }).then((response) => {
        if (!response.ok) throw new Error('runtime manifest HTTP ' + response.status);
        return response.json();
      }).then((loaded) => {
        if (controller.disposed) return;
        if (!['compose-ui-builder-runtime/v1', 'compose-ui-builder-runtime/v2'].includes(loaded.schema) ||
            loaded.runtimeId !== runtimeId || ![1, 2].includes(loaded.protocolVersion) ||
            typeof loaded.entrypoint !== 'string' ||
            !/^[A-Za-z0-9._/-]+$/.test(loaded.entrypoint) ||
            loaded.entrypoint.split('/').some((part) => !part || part === '.' || part === '..')) {
          throw new Error('pinned runtime manifest does not match the editor protocol');
        }
        manifest = loaded;
        frame.addEventListener('load', () => {
          controller.request('initialize', {});
          initializing = setInterval(() => {
            if (!initialized) controller.request('initialize', {});
          }, 250);
        }, { once: true });
        frame.src = root + loaded.entrypoint;
      }).catch((error) => {
        if (controller.disposed) return;
        controller.dispose();
        delete host.__uiBuilderCatalogRuntime;
        host.replaceChildren();
        host.textContent = 'Pinned catalog runtime unavailable: ' + error.message;
        host.__uiBuilderRuntimeError = error.message;
      });
    })()""",
  )

private fun readCatalogRuntimeInspection(surfaceId: String): String =
  js("document.getElementById(surfaceId)?.__uiBuilderInspectionJson || ''")

/** `{"key": "<id>@<revision>", "nodes": [...]}`, the runtime's last `undrawn` list, or empty. */
private fun readCatalogRuntimeUndrawn(surfaceId: String): String =
  js("document.getElementById(surfaceId)?.__uiBuilderUndrawnJson || ''")

@kotlinx.serialization.Serializable
private class RuntimeUndrawn(val key: String, val nodes: List<UiBuilderUndrawnNode>)

private fun readCatalogRuntimeError(surfaceId: String): String =
  js(
    """(function () {
      const error = document.getElementById(surfaceId)?.__uiBuilderRuntimeError;
      if (!error) return '';
      if (typeof error === 'string') return error;
      return (error.code ? error.code + ': ' : '') + (error.message || '');
    })()""",
  )

private fun readCatalogRuntimeCapabilities(surfaceId: String): String =
  js("document.getElementById(surfaceId)?.__uiBuilderCapabilities || ''")

private fun disposeCatalogRuntimeSurface(surfaceId: String): Unit =
  js(
    """(function () {
      const host = document.getElementById(surfaceId);
      if (!host) return;
      // Kept with its last drawing and inspection: a surface that adopts it for the same document
      // at the same size has nothing to re-render, and reads that inspection straight away.
      if (globalThis.__uiBuilderRuntimePool?.park(host)) return;
      host.__uiBuilderCatalogRuntime?.dispose();
      delete host.__uiBuilderCatalogRuntime;
      delete host.__uiBuilderInspectionJson;
      delete host.__uiBuilderInspection;
      host.remove();
    })()""",
  )

/**
 * Minimal editor-side vertical slice for the isolated runtime. The iframe owns design pixels; the
 * absolutely positioned sibling owns selection geometry and never participates in renderer layout.
 * Semantic actions target inspected Compose nodes by stable id; the sibling overlay remains
 * pointer-inert and outside the renderer's Compose tree.
 */
private fun mountSandboxRenderer(
  runtimeId: String,
  documentJson: String,
  authoring: Boolean,
): Unit =
  js(
    """(async function () {
      const UNDRAWN_KEY = 'undrawn';
       const root = '/ui-builder/runtime/' + encodeURIComponent(runtimeId) + '/';
      const response = await fetch(root + 'runtime-manifest.json', {
        credentials: 'same-origin', headers: { Accept: 'application/json' }
      });
      if (!response.ok) throw new Error('runtime manifest HTTP ' + response.status);
      const manifest = await response.json();
       if (!['compose-ui-builder-runtime/v1', 'compose-ui-builder-runtime/v2'].includes(manifest.schema) ||
           manifest.runtimeId !== runtimeId || ![1, 2].includes(manifest.protocolVersion) ||
          typeof manifest.entrypoint !== 'string' ||
          !/^[A-Za-z0-9._/-]+$/.test(manifest.entrypoint) ||
          manifest.entrypoint.split('/').some((part) => !part || part === '.' || part === '..')) {
         throw new Error('pinned runtime manifest does not match the editor protocol');
       }
       const protocolVersion = manifest.protocolVersion;
       const schema = 'compose-ui-builder-renderer/v' + protocolVersion;
       const renderedDocument = JSON.parse(documentJson);

      const shell = document.getElementById('composeApp');
      shell.replaceChildren();
      shell.style.position = 'relative';
      const frame = document.createElement('iframe');
      frame.id = 'ui-builder-renderer-frame';
      frame.title = 'Native Compose design renderer';
      frame.sandbox = 'allow-scripts';
      frame.style.cssText = 'position:absolute;inset:0;width:100%;height:100%;border:0;background:transparent';
      const overlay = document.createElement('div');
      overlay.id = 'ui-builder-renderer-overlay';
      overlay.setAttribute('aria-hidden', 'true');
      overlay.style.cssText = 'position:absolute;inset:0;pointer-events:none;overflow:hidden';
      shell.append(frame, overlay);

      let sequence = 0;
      let initialized = false;
       let initializeTimer = null;
       let activeSurface = null;
       const pending = new Map();
      const responses = new Map();
      const rendererGeometry = () => {
         const frameRect = frame.getBoundingClientRect();
         const shellRect = shell.getBoundingClientRect();
         const rendererWidth = activeSurface
           ? activeSurface.widthDp * activeSurface.density : frame.clientWidth;
         const rendererHeight = activeSurface
           ? activeSurface.heightDp * activeSurface.density : frame.clientHeight;
         return {
           offsetX: frameRect.left - shellRect.left,
           offsetY: frameRect.top - shellRect.top,
           scaleX: frameRect.width / rendererWidth,
           scaleY: frameRect.height / rendererHeight,
        };
      };
      const rendererToShell = (x, y) => {
        const geometry = rendererGeometry();
        return {
          x: geometry.offsetX + x * geometry.scaleX,
          y: geometry.offsetY + y * geometry.scaleY,
        };
      };
       const request = (type, payload) => {
        const requestId = 'browser-' + (++sequence);
        const document = type === 'renderDocument' ? payload?.document : null;
        const action = type === 'dispatchAction' ? payload : null;
        pending.set(requestId, {
          type,
          documentId: document?.id ?? action?.documentId,
          documentRevision: document?.revision ?? action?.documentRevision,
        });
        frame.contentWindow.postMessage(JSON.stringify({
          schema, protocolVersion, runtimeId, requestId, type, payload: payload || {}
        }), '*'); // opaque sandbox origins require `*`; source and response origin are checked.
         return requestId;
       };
       const renderPayload = () => {
         if (protocolVersion === 1) return { document: renderedDocument };
         const authoredDensity = Number(renderedDocument.environment?.density);
         const density = Number.isFinite(authoredDensity) && authoredDensity > 0
           ? authoredDensity : globalThis.devicePixelRatio || 1;
          activeSurface = {
            // The Jetcaster transport fixture proves semantic scrolling, so it is a device surface.
            // A coverage run (`?rendererDocument=`) gates the editor's authoring canvas, which a
            // catalog may draw differently from its device player, so it asks for that.
            mode: authoring ? 'authoring-unrolled' : 'device',
           widthDp: Math.max(1, frame.clientWidth),
           heightDp: Math.max(1, frame.clientHeight),
           density,
           surfaceId: 'editor',
         };
         return {
           document: renderedDocument,
           surface: activeSurface,
         };
       };
      const finiteBound = (value) => Number.isFinite(value) && Math.abs(value) <= 1000000;
      const validBounds = (bounds) => bounds == null || (
        finiteBound(bounds.x) && finiteBound(bounds.y) &&
        finiteBound(bounds.width) && finiteBound(bounds.height) &&
        bounds.width >= 0 && bounds.height >= 0
      );
      const validInspection = (inspection, expected) => {
        if (!inspection || inspection.schema !== 'compose-ui-builder-inspection/v1' ||
            inspection.documentId !== expected.documentId ||
            inspection.documentRevision !== expected.documentRevision ||
            inspection.coordinateSpace !== 'root-render-pixels' ||
            inspection.coordinatePrecision !== '1/64px' ||
            !Array.isArray(inspection.nodes) || inspection.nodes.length === 0 ||
            inspection.nodes.length > 10000 || !Array.isArray(inspection.slots) ||
            inspection.slots.length > 20000 || !inspection.generation ||
            inspection.generation.key !== inspection.documentId + '@' + inspection.documentRevision ||
            !Number.isInteger(inspection.generation.stabilityFrames) ||
            inspection.generation.stabilityFrames < 1 || inspection.generation.stabilityFrames > 120)
          return false;
        for (const field of ['expectedAuthoredNodeIds', 'expectedAuthoredTextNodeIds',
                             'measuredNodeIds', 'measuredTextNodeIds']) {
          if (!Array.isArray(inspection.generation[field]) ||
              inspection.generation[field].length > 10000) return false;
        }
        const ids = new Set();
        for (const node of inspection.nodes) {
          if (!node || typeof node.nodeId !== 'string' || !node.nodeId ||
              node.nodeId.length > 512 || ids.has(node.nodeId) || !validBounds(node.bounds) ||
              !node.semantics || !Array.isArray(node.semantics.actions) ||
              node.semantics.actions.length > 64) return false;
          if (node.text && (!Number.isInteger(node.text.lineCount) || node.text.lineCount < 0 ||
              !finiteBound(node.text.firstBaselineY) || !finiteBound(node.text.lastBaselineY)))
            return false;
          ids.add(node.nodeId);
        }
        return inspection.slots.every((slot) => slot &&
          typeof slot.parentNodeId === 'string' && slot.parentNodeId &&
          typeof slot.slotName === 'string' &&
          Array.isArray(slot.childNodeIds) && slot.childNodeIds.length <= 10000 &&
          Array.isArray(slot.measuredChildNodeIds) && slot.measuredChildNodeIds.length <= 10000 &&
          validBounds(slot.bounds));
      };
      const drawOverlay = (inspection) => {
        overlay.replaceChildren();
        const geometry = rendererGeometry();
        for (const node of inspection.nodes || []) {
          if (!node.bounds) continue;
          const marker = document.createElement('div');
          marker.dataset.nodeId = node.nodeId;
          marker.style.cssText = 'position:absolute;box-sizing:border-box;border:1px solid transparent';
          const topLeft = rendererToShell(node.bounds.x, node.bounds.y);
          marker.style.left = topLeft.x + 'px';
          marker.style.top = topLeft.y + 'px';
          marker.style.width = (node.bounds.width * geometry.scaleX) + 'px';
          marker.style.height = (node.bounds.height * geometry.scaleY) + 'px';
          overlay.append(marker);
        }
        globalThis.__uiBuilderSandboxInspection = inspection;
        globalThis.__uiBuilderSandboxOverlayCount = overlay.childElementCount;
      };
      addEventListener('message', (event) => {
        if (event.source !== frame.contentWindow || event.origin !== 'null' || typeof event.data !== 'string') return;
        let message;
        try { message = JSON.parse(event.data); } catch { return; }
        if (message.schema !== schema || message.protocolVersion !== protocolVersion ||
            message.runtimeId !== runtimeId || !pending.has(message.requestId)) return;
        const expected = pending.get(message.requestId);
        const expectedResponse = expected.type === 'initialize' ? 'initialized' :
          expected.type === 'renderDocument' ? 'rendered' :
          expected.type === 'dispatchAction' ? 'actionDispatched' : null;
        if (message.type !== 'error' && message.type !== expectedResponse) return;
        if ((message.type === 'rendered' || message.type === 'actionDispatched') &&
            !validInspection(message.payload?.inspection, expected)) return;
        pending.delete(message.requestId);
        responses.set(message.requestId, message);
        if (message.type === 'initialized') {
          if (initialized) return;
          initialized = true;
          if (initializeTimer !== null) clearInterval(initializeTimer);
           request('renderDocument', renderPayload());
        } else if (message.type === 'rendered') {
          drawOverlay(message.payload.inspection);
          // What the runtime did not draw as itself (absent from runtimes that predate it), where a
          // coverage gate reads it: an unsupported node here is a canvas disagreeing with export.
          const undrawn = message.payload[UNDRAWN_KEY];
          if (Array.isArray(undrawn)) {
            (globalThis.__uiBuilderUndrawn ??= {})[message.payload.inspection.generation.key] =
              undrawn;
          }
          document.documentElement.dataset.uiBuilderSandboxReady = 'true';
        } else if (message.type === 'actionDispatched') {
          drawOverlay(message.payload.inspection);
        } else if (message.type === 'error') {
          globalThis.__uiBuilderSandboxLastError = message.payload;
        }
      });
      frame.addEventListener('load', () => {
        request('initialize');
        initializeTimer = setInterval(() => {
          if (!initialized) request('initialize');
        }, 250);
      });
      frame.src = root + manifest.entrypoint;
      globalThis.__uiBuilderSandboxDispatchAction = (payload) => request('dispatchAction', payload);
      globalThis.__uiBuilderSandboxResponse = (requestId) => responses.get(requestId) || null;
      globalThis.__uiBuilderSandboxActivateNode = (nodeId) => {
        const inspection = globalThis.__uiBuilderSandboxInspection;
        return request('dispatchAction', {
          documentId: inspection.documentId,
          documentRevision: inspection.documentRevision,
          nodeId,
          kind: 'activate',
        });
      };
      globalThis.__uiBuilderSandboxScrollNodeBy = (nodeId, deltaY) => {
        const inspection = globalThis.__uiBuilderSandboxInspection;
        return request('dispatchAction', {
          documentId: inspection.documentId,
          documentRevision: inspection.documentRevision,
          nodeId,
          kind: 'scrollBy',
          deltaX: 0,
          deltaY,
        });
      };
    })()""",
  )

internal data class LiveSessionConfig(
  val catalogSystemId: String,
  /**
   * The catalog the URL itself named (`?catalog=`), or null when [catalogSystemId] is the default.
   * Only a named catalog reveals an unlisted one in the chooser.
   */
  val urlCatalogSystemId: String? = null,
  val designId: String,
  /**
   * What in the design this URL means: a revision, a node, a thread. Parsed by
   * [parseDesignUrlSelectors] in common code so the grammar has one tested definition.
   */
  val selectors: DesignUrlSelectors,
  val actorId: String,
  val clientId: String,
  val httpEndpoint: String,
  val webSocketEndpoint: String,
  val startWithNewDesign: Boolean,
  val operationIdPrefix: String,
  val displayName: String,
  val colorArgbHex: String,
  /**
   * Whether this design lives in the browser rather than on the server (`?storage=local`). A query
   * because it says where the design is kept, not which design; the server never sees it.
   */
  val localStorage: Boolean,
  /**
   * Whether the server will take this caller's edits, as `/identity` reported it; older servers
   * don't say, which reads as yes. A hint for the UI only; the server authorizes every write.
   */
  val canWrite: Boolean = true,
  val designVisibilitySupported: Boolean = false,
  /** Why [canWrite] is false, in the server's words. */
  val writeDeniedReason: String? = null,
  /** Where to sign in and come back here, when the server offers GitHub sign-in to this caller. */
  val signInUrl: String? = null,
  /**
   * The edit that made a read-only caller's copy, to apply once the copy opens. In memory only, so
   * a reload doesn't apply it twice.
   */
  val carriedCommand: DesignCommandV1? = null,
  /** The server design this browser copy was just made from, for the notice that says so. */
  val copiedFromDesignId: String? = null,
  /** Why the copy was made, when it was not the caller's own first edit: a refused save. */
  val copiedBecause: String? = null,
)

/**
 * The current-catalog recovery preview for [designId]. A refusal throws with the service's own
 * sentence (the route answers `{"error": …}`), not just `HTTP 409`: the page shows it under the
 * unavailable notice, and "catalog remote-m3 is not served by this runtime" is the whole diagnosis.
 */
internal suspend fun fetchCatalogRecovery(designId: String): CatalogUpgradePreviewV1 {
  val (status, body) =
    fetchWithStatus(
      sameOriginRequestUrl(
        "/api/ui-builder/v1/designs/${encodeUriComponent(designId)}/catalog-recovery",
      ),
    )
  if (status !in 200..299) {
    throw IllegalStateException(catalogRecoveryRefusal(status, body))
  }
  return catalogRecoveryJson.decodeFromString<BrowserCatalogRecoveryPayload>(body).preview
}

/** The refusal's `error` sentence, or `HTTP <status>` when the body carries none. */
internal fun catalogRecoveryRefusal(status: Int, body: String): String =
  runCatching {
    catalogRecoveryJson.decodeFromString<BrowserCatalogRecoveryRefusal>(body).error
  }
    .getOrNull()
    ?.takeIf { it.isNotBlank() } ?: "HTTP $status"

@Serializable private data class BrowserCatalogRecoveryRefusal(val error: String = "")

private val catalogRecoveryJson = Json { ignoreUnknownKeys = true }

@JsFun("() => window.location.reload()") internal external fun reloadBrowserPage()

@JsFun(
  """(revision, revisionPinned, nodeId, threadId, inspectorMode) => {
    globalThis.__uiBuilderDesignSelectors = {
      revision, revisionPinned, nodeId, threadId, inspectorMode
    };
    const dataset = document.documentElement.dataset;
    dataset.uiBuilderSelectedNode = nodeId;
    dataset.uiBuilderSelectedThread = threadId;
    dataset.uiBuilderInspectorMode = inspectorMode;
    dataset.uiBuilderPinnedRevision = revisionPinned ? revision : '';
  }""",
)
internal external fun publishDesignSelectors(
  revision: String,
  revisionPinned: Boolean,
  nodeId: String,
  threadId: String,
  inspectorMode: String,
)

/**
 * One native render of a design: the host compiles it and draws it with real Compose. Decoding
 * lives here so the editor only sees an [ImageBitmap].
 *
 * Three distinct outcomes: a 422 is the generator refusing the design (actionable reasons), any
 * other non-200 is a host failure, and a 200 with no frame means the compile lane produced none.
 */
internal suspend fun requestNativeRender(
  designId: String,
  revision: Long? = null,
  hostShape: WearWidgetHostShape = WearWidgetHostShape.Default,
): UiBuilderNativeRender {
  val response =
    BrowserUiBuilderHttpTransport()
      .post(
        UiBuilderHttpRequest(
          // The revision rides in the query, as it does on the export routes: absent means the
          // current committed revision, which is what an unpinned editor asks for.
          endpoint =
            "/api/ui-builder/v1/designs/$designId/native-preview" +
              (revision?.let { "?revision=$it" } ?: ""),
          contentType = "application/json",
          // The host shape goes in the body (what to draw), not the query (which version). Hosts
          // that predate the field draw the squircle.
          body = "{\"hostShape\":\"${hostShape.id}\"}",
        ),
      )
  if (response.statusCode == 422) {
    val refusal =
      nativePreviewJson.decodeFromString(NativePreviewRefusal.serializer(), response.body)
    return UiBuilderNativeRender(refusals = refusal.reasons)
  }
  if (response.statusCode != 200) {
    return UiBuilderNativeRender(
      failure = "the host answered ${response.statusCode} to a native render request",
    )
  }
  val result = nativePreviewJson.decodeFromString(NativePreviewResult.serializer(), response.body)
  result.compileError?.let {
    return UiBuilderNativeRender(failure = it)
  }
  val encoded = result.imageBase64 ?: return UiBuilderNativeRender()
  // The compile lane's `image` is a `data:image/png;base64,…` URI; accept both prefixed and bare
  // base64.
  val payload = encoded.substringAfterLast("base64,")
  return UiBuilderNativeRender(
    image = Image.makeFromEncoded(Base64.decode(payload)).toComposeImageBitmap(),
    nodeBounds =
      result.nodeBounds.mapValues { (_, box) ->
        UiBuilderNativeNodeBounds(x = box.x, y = box.y, width = box.width, height = box.height)
      },
    // Where the same compile can be *watched*. Absent on a host with no Stage-2 redemption, and on
    // a design whose mode has no daemon backend here — in both cases the pane keeps the still.
    live =
      result.live?.let { UiBuilderNativeLive(sessionId = it.sessionId, previewId = it.previewId) },
  )
}

/** Tolerant: a field added to the native-render payload must not blank the pane. */
private val nativePreviewJson = Json { ignoreUnknownKeys = true }

@kotlinx.serialization.Serializable
private data class NativePreviewResult(
  val imageBase64: String? = null,
  val taggedNodeIds: List<String> = emptyList(),
  /** Design node id → its box on the frame, in the frame's own pixels. See `nodeBounds` there. */
  val nodeBounds: Map<String, NativePreviewNodeBounds> = emptyMap(),
  val compileError: String? = null,
  /** Where to open the live stream for this render — see `NativePreviewLiveV1` on the server. */
  val live: NativePreviewLive? = null,
)

@kotlinx.serialization.Serializable
private data class NativePreviewLive(val sessionId: String, val previewId: String)

@kotlinx.serialization.Serializable
private data class NativePreviewNodeBounds(
  val x: Int = 0,
  val y: Int = 0,
  val width: Int = 0,
  val height: Int = 0,
)

@kotlinx.serialization.Serializable
private data class NativePreviewRefusal(val reasons: List<String> = emptyList())

internal suspend fun loadRemoteComposeSources(catalogSystemId: String): List<RemoteComposeSource> =
  try {
    parseRemoteComposeSources(fetchText(catalogAssetPath(catalogSystemId, "/api/previews")))
  } catch (failure: Throwable) {
    emptyList()
  }

/** Bytes rather than text: a Remote Compose document is a binary wire format. */
internal suspend fun fetchBase64(url: String, document: String? = null): String =
  suspendCancellableCoroutine { continuation ->
    fetchBase64Promise(sameOriginRequestUrl(url), document)
      .then { value ->
        if (continuation.isActive) continuation.resume(value.toString())
        null
      }
      .catch { error ->
        if (continuation.isActive) {
          continuation.resumeWithException(IllegalStateException(error.toString()))
        }
        null
      }
  }

@JsFun(
  """(url, document) => fetch(url, document == null ? undefined : {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: document,
  }).then((response) => {
    if (!response.ok) return response.text().then((body) => {
      throw new Error('HTTP ' + response.status + (body ? ': ' + body : ''));
    });
    return response.arrayBuffer();
  }).then((buffer) => {
    const bytes = new Uint8Array(buffer);
    let binary = '';
    // Chunked: `String.fromCharCode(...bytes)` spreads every byte as an argument, and a document of
    // any size overflows the call stack.
    for (let offset = 0; offset < bytes.length; offset += 8192) {
      binary += String.fromCharCode.apply(null, bytes.subarray(offset, offset + 8192));
    }
    return btoa(binary);
  })""",
)
private external fun fetchBase64Promise(url: String, document: String?): Promise<JsString>

/**
 * A catalog's `/templates` answer, fetched once per page for each catalog revision. The chooser
 * installs the catalog list at start and again when a design opens, and creating a design reads
 * them too: uncached, every catalog's templates were fetched two or three times per load. A failure
 * is not kept, so the next caller asks again.
 */
internal suspend fun fetchCatalogTemplates(catalog: CatalogCapabilityV1): String {
  val id = catalog.benchmark.catalogSystemId
  val key = id + "@" + catalog.benchmark.catalogRevision
  catalogTemplateTexts[key]?.let {
    return it.await()
  }
  val pending = CompletableDeferred<String>()
  catalogTemplateTexts[key] = pending
  try {
    val text = fetchText("/api/ui-builder/v1/catalogs/${encodeUriComponent(id)}/templates")
    // Kept only when it is a publication for exactly this catalog revision. One for another (a
    // catalog updated mid-load) is still handed back for the caller to refuse and fall back from,
    // but a later caller asks again rather than being handed the same refusal until a reload.
    if (!isCatalogTemplatePublication(text, catalog)) catalogTemplateTexts.remove(key)
    pending.complete(text)
  } catch (failure: Throwable) {
    catalogTemplateTexts.remove(key)
    pending.completeExceptionally(failure)
  }
  return pending.await()
}

private val catalogTemplateTexts = HashMap<String, CompletableDeferred<String>>()

internal suspend fun fetchText(url: String): String = suspendCancellableCoroutine { continuation ->
  fetchTextPromise(sameOriginRequestUrl(url))
    .then { value ->
      if (continuation.isActive) continuation.resume(value.toString())
      null
    }
    .catch { error ->
      if (continuation.isActive) {
        continuation.resumeWithException(IllegalStateException(error.toString()))
      }
      null
    }
}

@JsFun(
  """(url) => fetch(url).then((response) => {
    if (!response.ok) throw new Error('HTTP ' + response.status);
    return response.text();
  })""",
)
private external fun fetchTextPromise(url: String): Promise<JsString>

@JsFun("() => new URLSearchParams(globalThis.location.search).get('mode') || 'interactive-editor'")
private external fun captureMode(): String

@JsFun(
  """() => {
    const params = new URLSearchParams(globalThis.location.search);
    return params.get('session') === 'live' || !params.has('mode');
  }""",
)
private external fun liveSessionEnabled(): Boolean

/**
 * Everything a design kept in this browser needs, assembled once per session. [store] is the
 * browser's keys; [catalogs] is network-first with the last answer kept (so offline reloads work);
 * [service] is the reducer answering the same v1 requests as the server; [text] applies
 * network-first to the device presets and seed fixture.
 */
internal class BrowserLocalSession(config: LiveSessionConfig) {
  private val storage = BrowserLocalDesignStorage()
  val store: LocalDesignStore = LocalDesignStore(storage)
  val catalogs: CachingLocalCatalogSource =
    CachingLocalCatalogSource(
      storage,
      fingerprint = ::listedCatalogFingerprint,
      remote =
        LocalCatalogSource {
          loadLiveCatalogs(
            UiBuilderProtocolHttpClient(
              actorId = config.actorId,
              endpoint = config.httpEndpoint,
              transport = BrowserUiBuilderHttpTransport(),
              requestIds = MonotonicUiBuilderRequestIds("${config.clientId}-catalog"),
            ),
          )
        },
    )
  val templates = LocalCatalogTemplates(storage)
  val text: CachedLocalText = CachedLocalText(storage)
  val service: LocalUiBuilderService =
    LocalUiBuilderService(store, catalogs, clock = ::browserNowMillis)

  /** True once this session has fallen back to what the browser stored, which is "offline". */
  val offline: Boolean
    get() = catalogs.servedFromStorage
}

internal fun liveSessionConfig(identity: ServerIdentity): LiveSessionConfig =
  liveSessionConfig(identity.actorId)
    .copy(
      canWrite = identity.canWrite,
      designVisibilitySupported = identity.designVisibilitySupported,
      writeDeniedReason = identity.writeDeniedReason,
      signInUrl = identity.signInUrl,
    )

internal fun liveSessionConfig(serverActorId: String?): LiveSessionConfig {
  val catalogSystemId = liveConfigValue("catalog", uiBuilderCatalogFromPath())
  val defaultDesignId =
    if (catalogSystemId == "m3-catalog") "jetcaster-discover"
    else "$catalogSystemId-jetcaster-discover"
  // `/ui-builder/<designId>` is canonical; `?designId=` still works and the path wins if both are
  // present. Neither creates a design: that is the New design `POST` or a `PUT` of the design's API
  // resource.
  val pathDesignId = uiBuilderDesignFromPath()
  val designNamedInPath = pathDesignId.isNotEmpty()
  return LiveSessionConfig(
      catalogSystemId = catalogSystemId,
      urlCatalogSystemId = catalogSystemId.takeIf { liveConfigPresent("catalog") },
      selectors = parseDesignUrlSelectors(locationSearch(), locationHash()),
      designId =
        if (designNamedInPath) pathDesignId else liveConfigValue("designId", defaultDesignId),
      actorId = liveConfigValue("actor", serverActorId ?: "browser-user"),
      clientId = liveConfigValue("clientId", "browser-editor"),
      httpEndpoint = liveConfigValue("endpoint", "/api/ui-builder/v1/requests"),
      webSocketEndpoint =
        liveConfigValue(
          "updatesEndpoint",
          "/api/ui-builder/v1/designs/{designId}/updates",
        ),
      startWithNewDesign = !designNamedInPath && !liveConfigPresent("designId"),
      operationIdPrefix = "${liveConfigValue("clientId", "browser-editor")}-${livePageNonce()}",
      displayName =
        liveConfigValue("displayName", serverActorId?.substringAfterLast(':') ?: "Browser user"),
      colorArgbHex = liveConfigValue("color", "#FF6574CD"),
      localStorage = localDesignStorageRequested(),
    )
    .also {
      require(Regex("[A-Za-z0-9][A-Za-z0-9._-]*").matches(it.catalogSystemId)) {
        "live catalog must be a safe catalog id"
      }
      require(it.designId.isNotBlank()) { "live designId must not be blank" }
      require(!designNamedInPath || Regex("[A-Za-z0-9][A-Za-z0-9._-]*").matches(it.designId)) {
        "a design named in the path must be path-safe"
      }
      require(it.actorId.isNotBlank()) { "live actor must not be blank" }
      require(it.clientId.isNotBlank()) { "live clientId must not be blank" }
      require(Regex("#[0-9A-Fa-f]{8}").matches(it.colorArgbHex)) { "live color must be #AARRGGBB" }
    }
}

/**
 * The Screen inspector's device frames, read from the server, which derives them from the JVM-only
 * `DeviceDimensions`. A failure is not fatal: the inspector falls back to raw width/height/density
 * fields.
 */
internal suspend fun loadDevicePresets(
  cache: CachedLocalText?,
  /** This host's route by default; an MCP App reads them from the URL its shell names. */
  path: String = DEVICE_PRESETS_PATH,
): List<UiBuilderDevicePreset> =
  try {
    devicePresetJson
      .decodeFromString(
        DevicePresetsPayload.serializer(),
        cache?.text(path) { fetchText(it) } ?: fetchText(path),
      )
      .presets
      .map {
        UiBuilderDevicePreset(
          id = it.id,
          label = it.label,
          group = it.group,
          widthDp = it.widthDp,
          heightDp = it.heightDp,
          density = it.density,
        )
      }
  } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
    throw cancelled
  } catch (_: Throwable) {
    // Throwable, not Exception: a refusal thrown in JS (`sameOriginRequestUrl`) arrives as a
    // JsException, and an MCP App that could not read its presets must still start, without them.
    emptyList()
  }

/**
 * Who the server says this page is, what it may do, and where to sign in if nobody yet. [actorId]
 * null means the server wouldn't say; [authenticationRequired] is a 401, with [signInUrl] when
 * offered.
 */
internal data class ServerIdentity(
  val actorId: String?,
  val canWrite: Boolean = true,
  val designVisibilitySupported: Boolean = false,
  val writeDeniedReason: String? = null,
  val signInUrl: String? = null,
  val authenticationRequired: Boolean = false,
)

/** Asks `/identity`. Never fatal: any failure is an identity that says nothing. */
internal suspend fun resolveServerIdentity(): ServerIdentity =
  try {
    val (status, body) = fetchWithStatus(sameOriginRequestUrl(IDENTITY_PATH))
    when {
      status in 200..299 -> {
        val payload = identityJson.decodeFromString(IdentityPayload.serializer(), body)
        ServerIdentity(
          actorId = payload.actorId.takeIf { it.isNotBlank() },
          // Absent from an older server: it would take the edit, as it always has.
          canWrite = payload.canWrite ?: true,
          designVisibilitySupported = payload.designVisibilitySupported,
          writeDeniedReason = payload.writeDeniedReason,
          signInUrl = payload.signInUrl,
        )
      }
      status == 401 ->
        ServerIdentity(
          actorId = null,
          canWrite = false,
          // An older server answers plain text; only a JSON refusal carries the way in.
          signInUrl =
            runCatching { identityJson.decodeFromString(IdentityPayload.serializer(), body) }
              .getOrNull()
              ?.signInUrl,
          authenticationRequired = true,
        )
      else -> ServerIdentity(actorId = null)
    }
  } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
    throw cancelled
  } catch (failure: Throwable) {
    println("compose-ui-builder: could not resolve the server identity: $failure")
    ServerIdentity(actorId = null)
  }

/**
 * A GET answered whatever its status, as `status to body`: `/identity`, because a 401's body says
 * where to sign in, and catalog recovery, because a refusal's body says why.
 */
private suspend fun fetchWithStatus(url: String): Pair<Int, String> =
  suspendCancellableCoroutine { continuation ->
    fetchWithStatusPromise(url)
      .then { value ->
        val text = value.toString()
        if (continuation.isActive) {
          continuation.resume(
            text.substringBefore('\n').toIntOrNull()?.let { it to text.substringAfter('\n', "") }
              ?: (0 to ""),
          )
        }
        null
      }
      .catch { error ->
        if (continuation.isActive) {
          continuation.resumeWithException(IllegalStateException(error.toString()))
        }
        null
      }
  }

@JsFun(
  """(url) => fetch(url, { credentials: 'same-origin' })
    .then((response) => response.text().then((text) => response.status + '\n' + text))""",
)
private external fun fetchWithStatusPromise(url: String): Promise<JsString>

/** Leaves the editor for [url] — the server's sign-in, which returns here afterwards. */
@JsFun("(url) => globalThis.location.assign(url)") internal external fun navigateTo(url: String)

/**
 * The actor id the server authenticated this page as, or `null` when it won't say. The caller then
 * keeps a default so an unauthenticated page still renders.
 */
internal suspend fun resolveServerActorId(): String? =
  try {
    identityJson
      .decodeFromString(IdentityPayload.serializer(), fetchText(IDENTITY_PATH))
      .actorId
      .takeIf { it.isNotBlank() }
  } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
    throw cancelled
  } catch (failure: Throwable) {
    // `Throwable`, not `Exception`: browser-level failures (insecure origin, engine-rejected
    // `fetch`) arrive as Kotlin/Wasm `JsException`, which is not an `Exception`, and would
    // otherwise crash the composition. Best-effort, so any failure is `null`.
    println("compose-ui-builder: could not resolve the server actor: $failure")
    null
  }

/**
 * How long a settings change waits before it is stored: one request per slider drag, but short
 * enough to survive closing the tab. Unchanged pictures take the bytes-free settings route.
 */
internal const val REFERENCE_SAVE_DEBOUNCE_MILLIS = 600L

private const val IDENTITY_PATH = "/api/ui-builder/v1/identity"

/** Tolerant for the same reason as the presets: a new identity field must not blank the actor. */
private val identityJson = Json { ignoreUnknownKeys = true }

@kotlinx.serialization.Serializable
private data class IdentityPayload(
  val actorId: String = "",
  val canWrite: Boolean? = null,
  val designVisibilitySupported: Boolean = false,
  val writeDeniedReason: String? = null,
  val signInUrl: String? = null,
)

/**
 * Encoded, because a legacy design id may contain `#` or `/`, which would silently address the
 * wrong report.
 */
private fun componentDriftPath(designId: String, revision: Long?): String =
  "/api/ui-builder/v1/designs/${encodeUrlComponent(designId)}/component-drift" +
    // The revision on screen, not the head, so the report matches the components that revision
    // holds.
    (revision?.let { "?revision=$it" } ?: "")

/** Tolerant like the rest: a state or field this build does not know must not blank the report. */
private val componentDriftJson = Json { ignoreUnknownKeys = true }

@kotlinx.serialization.Serializable
private data class ComponentDriftPayload(val components: List<ComponentDriftWire> = emptyList())

@kotlinx.serialization.Serializable
private data class ComponentDriftWire(
  val componentKey: String = "",
  val system: String = "",
  val componentId: String = "",
  val paletteId: String = "",
  val state: String = "",
  val importedDigest: String = "",
  val currentDigest: String? = null,
)

/**
 * Whether the shared components this design imported still match their source library; the document
 * embeds component bodies, so only the server can answer.
 *
 * Not fatal, like [loadDevicePresets]: hosts without a component library answer 404. Unrecognised
 * states are dropped.
 */
internal suspend fun loadComponentDrift(
  designId: String,
  revision: Long?,
): List<ComponentDriftFinding> =
  try {
    componentDriftJson
      .decodeFromString(
        ComponentDriftPayload.serializer(),
        fetchText(componentDriftPath(designId, revision)),
      )
      .components
      .mapNotNull { row ->
        val state =
          when (row.state) {
            "unchanged" -> ComponentDriftState.UNCHANGED
            "drifted" -> ComponentDriftState.DRIFTED
            "withdrawn" -> ComponentDriftState.WITHDRAWN
            "unusable" -> ComponentDriftState.UNUSABLE
            else -> return@mapNotNull null
          }
        ComponentDriftFinding(
          componentKey = row.componentKey,
          system = row.system,
          componentId = row.componentId,
          paletteId = row.paletteId,
          state = state,
          importedDigest = row.importedDigest,
          currentDigest = row.currentDigest,
        )
      }
  } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
    throw cancelled
  } catch (_: Exception) {
    emptyList()
  }

private const val DEVICE_PRESETS_PATH = "/api/ui-builder/v1/device-presets"

/** Tolerant on purpose: a server that learns a new preset field must not blank the whole menu. */
private val devicePresetJson = Json { ignoreUnknownKeys = true }

@kotlinx.serialization.Serializable
private data class DevicePresetsPayload(val presets: List<DevicePresetWire> = emptyList())

@kotlinx.serialization.Serializable
private data class DevicePresetWire(
  val id: String,
  val label: String,
  val group: String,
  val widthDp: Int,
  val heightDp: Int,
  val density: Double,
)

/**
 * The component record this host generates [catalogSystemId]'s exports from, or null.
 *
 * Null on any failure (no record, older host without the route, offline): the editor then uses the
 * record embedded in this build. Unknown keys are ignored so newer records still parse; the host
 * decides which schema versions it serves.
 */
internal suspend fun fetchCatalogRecord(catalogSystemId: String): ComponentRecordFile? =
  runCatchingCancellable {
    catalogRecordJson.decodeFromString<ComponentRecordFile>(
      fetchText(
        "/api/ui-builder/v1/catalogs/${encodeUriComponent(catalogSystemId)}/component-record",
      ),
    )
  }
  .getOrNull()

private val catalogRecordJson = Json { ignoreUnknownKeys = true }

/** The last list [loadLiveCatalogs] returned and the fingerprint of the answer it came from. */
private var lastListedCatalogs: Pair<List<CatalogCapabilityV1>, String>? = null

/**
 * The fingerprint of the answer [catalogs] was decoded from, when it is exactly (by identity) the
 * list [loadLiveCatalogs] last returned; see `CachingLocalCatalogSource`.
 */
internal fun listedCatalogFingerprint(catalogs: List<CatalogCapabilityV1>): String? =
  lastListedCatalogs?.takeIf { it.first === catalogs }?.second

/** The catalog list; with [summary], possibly a summary list (see `listCatalogs`). */
internal suspend fun loadLiveCatalogs(
  http: UiBuilderProtocolHttpClient,
  summary: Boolean = false,
): List<CatalogCapabilityV1> =
  when (val result = http.listCatalogs(summary)) {
    is UiBuilderHttpResult.Response -> {
      val catalogs =
        result.response as? CatalogsResponseV1 ?: error("unexpected list-catalogs response")
      catalogs.catalogs.also { listed ->
        lastListedCatalogs = result.sourceFingerprint?.let { listed to it }
      }
    }
    is UiBuilderHttpResult.ServiceError -> error(result.error.message)
    is UiBuilderHttpResult.SnapshotRequired -> error(result.error.message)
  }

@JsFun("""() => new URL(globalThis.location.href).searchParams.get('catalog') || 'm3-catalog'""")
private external fun uiBuilderCatalogFromPath(): String

@JsFun("() => globalThis.location.pathname") private external fun locationPathname(): String

private fun uiBuilderDesignFromPath(): String =
  designIdFromUiBuilderPath(locationPathname(), uiBuilderBasePath)

/**
 * The editor page's `<meta name="ui-builder-base-path">`, or null on a page without one — every
 * host but a builder host serving the editor at its root.
 */
@JsFun(
  """() => globalThis.document?.querySelector('meta[name="ui-builder-base-path"]')
    ?.getAttribute('content') ?? null""",
)
private external fun uiBuilderBasePathMeta(): String?

/**
 * Where this host serves the editor's pages: `/ui-builder/`, or `/` on a builder host serving the
 * editor at its root. The one value every page navigation and shared link below is built from; see
 * [normalizeUiBuilderBasePath] for what stays under `/ui-builder/` regardless.
 */
internal val uiBuilderBasePath: String by lazy {
  normalizeUiBuilderBasePath(uiBuilderBasePathMeta())
}

/** One of the shell's `<meta>`s by [name], or null on a page without it. */
@JsFun(
  """(name) => globalThis.document?.querySelector('meta[name="' + name + '"]')
    ?.getAttribute('content') ?? null""",
)
private external fun uiBuilderMeta(name: String): String?

/**
 * This host's brand, from the shell's `ui-builder-brand-*` and `ui-builder-catalogs` metas, or null
 * on a host that writes none of them — every host but a white-labelled one. See [UiBuilderBrand].
 */
internal val uiBuilderBrand: UiBuilderBrand? by lazy {
  UiBuilderBrand.parse(
    name = uiBuilderMeta(UiBuilderBrand.NAME_META),
    accent = uiBuilderMeta(UiBuilderBrand.ACCENT_META),
    home = uiBuilderMeta(UiBuilderBrand.HOME_META),
    catalogs = uiBuilderMeta(UiBuilderBrand.CATALOGS_META),
  )
}

/**
 * The canonical URL for one design: `<base>/<designId>` (see [uiBuilderBasePath]).
 *
 * Only identity and transport query values survive (`session`, `create`, `designId`, `template` and
 * `state` are dropped). Selectors are carried over so a legacy link to a node still names it:
 * `revision` and `node` from the opening values, the fragment verbatim.
 */
@JsFun(
  """(path, carried, revision, node) => {
    const current = new URL(globalThis.location.href);
    const next = new URL(path, current.origin);
    carried.split(',').forEach((name) => {
      const value = current.searchParams.get(name);
      if (value !== null) next.searchParams.set(name, value);
    });
    if (revision) next.searchParams.set('revision', revision);
    if (node) next.searchParams.set('node', node);
    next.hash = current.hash;
    if (next.toString() !== current.toString()) {
      globalThis.history.replaceState(null, '', next.toString());
    }
  }""",
)
private external fun canonicalizeUiBuilderUrlWith(
  path: String,
  carried: String,
  revision: String,
  node: String,
)

/**
 * Keeps the identity query named in [DESIGN_URL_IDENTITY_KEYS], the same list the link builder
 * refuses, so tokens don't leak into shared links.
 */
internal fun canonicalizeUiBuilderUrl(
  designId: String,
  selectors: DesignUrlSelectors,
) =
  canonicalizeUiBuilderUrlWith(
    designPageAddress(uiBuilderBasePath, designId),
    DESIGN_URL_IDENTITY_KEYS.joinToString(","),
    selectors.revision?.toString().orEmpty(),
    selectors.nodeId.orEmpty(),
  )

@JsFun("() => globalThis.location.search") private external fun locationSearch(): String

@JsFun("() => globalThis.location.hash") private external fun locationHash(): String

/**
 * The next time the address bar's fragment changes, whatever changed it.
 *
 * A fragment-only navigation (a `#thread=` link or Back) doesn't reload the app, so without this
 * the panel keeps showing the startup thread. One promise per change, re-armed by the consuming
 * loop, since that is what Kotlin/Wasm can await.
 */
@JsFun(
  """() => new Promise((resolve) => {
    globalThis.addEventListener(
      'hashchange',
      () => resolve(globalThis.location.hash),
      { once: true },
    );
  })""",
)
private external fun awaitHashChangePromise(): Promise<JsString>

internal suspend fun awaitHashChange(): String = suspendCancellableCoroutine { continuation ->
  awaitHashChangePromise()
    .then { value ->
      if (continuation.isActive) continuation.resume(value.toString())
      null
    }
    .catch { error ->
      if (continuation.isActive) {
        continuation.resumeWithException(IllegalStateException(error.toString()))
      }
      null
    }
}

/**
 * Takes one selector back out of the address bar, without a round trip or history entry, so a
 * copied URL never names a layer no longer selected. `replaceState` because selection is not
 * navigation.
 */
@JsFun(
  """(name) => {
    const current = new URL(globalThis.location.href);
    if (!current.searchParams.has(name)) return;
    current.searchParams.delete(name);
    globalThis.history.replaceState(null, '', current.toString());
  }""",
)
internal external fun dropDesignUrlQuery(name: String)

/**
 * Takes a `?token=` back out of the address bar as the page starts. Token-gated hosts normally
 * already redirect it away into a cookie; this covers other arrivals so the token doesn't land in
 * history or copied links.
 */
internal fun stripPageToken() = dropDesignUrlQuery("token")

/** The same, for `#thread=`. Setting an empty hash drops the `#` with it. */
@JsFun(
  """() => {
    const current = new URL(globalThis.location.href);
    if (!current.hash) return;
    current.hash = '';
    globalThis.history.replaceState(null, '', current.toString());
  }""",
)
internal external fun dropDesignUrlFragment()

/**
 * Leaves a pinned revision for the design as it stands. A real navigation, since the pinned page
 * has no socket; the identity query rides along.
 */
@JsFun(
  """() => {
    const current = new URL(globalThis.location.href);
    current.searchParams.delete('revision');
    globalThis.location.assign(current.toString());
  }""",
)
internal external fun goToLatestRevision()

/**
 * The same canonical URL, now naming this browser as where the design is kept. `replaceState`
 * rather than navigating: the change matters for the next visit.
 */
@JsFun(
  """(path) => {
    const current = new URL(globalThis.location.href);
    const next = new URL(path, current.origin);
    ['token', 'actor', 'clientId', 'displayName', 'color', 'endpoint', 'updatesEndpoint']
      .forEach((name) => {
        const value = current.searchParams.get(name);
        if (value !== null) next.searchParams.set(name, value);
      });
    next.searchParams.set('storage', 'local');
    globalThis.history.replaceState(null, '', next.toString());
  }""",
)
private external fun enterLocalDesignUrlAt(path: String)

internal fun enterLocalDesignUrl(designId: String) =
  enterLocalDesignUrlAt(designPageAddress(uiBuilderBasePath, designId))

/** Follow a `navigatePage` action while retaining only the identity and transport query values. */
@JsFun(
  """(path) => {
    const current = new URL(globalThis.location.href);
    const next = new URL(path, current.origin);
    ['token', 'actor', 'clientId', 'displayName', 'color', 'endpoint', 'updatesEndpoint']
      .forEach((name) => {
        const value = current.searchParams.get(name);
        if (value !== null) next.searchParams.set(name, value);
      });
    globalThis.location.assign(next.toString());
  }""",
)
private external fun navigateToUiBuilderPageAt(path: String)

internal fun navigateToUiBuilderPage(catalogSystemId: String, designId: String) =
  navigateToUiBuilderPageAt(uiBuilderPagePath(uiBuilderBasePath, catalogSystemId, designId))

/** The origin this page was served from, which is the server a design taken offline came from. */
@JsFun("""() => globalThis.location.origin""") internal external fun pageOrigin(): String

/**
 * Submit the New design form: a real `POST`, whose `303` the browser follows to the permalink. A
 * form rather than `fetch`, which would follow the redirect itself and leave the URL unchanged. The
 * identity query rides on the action URL.
 */
@JsFun(
  """(catalogSystemId, designId, templateId, state, publicRead, title, carried) => {
    const current = new URL(globalThis.location.href);
    const action = new URL(
      '/ui-builder/designs',
      current.origin,
    );
    carried.split(',').forEach((name) => {
      const value = current.searchParams.get(name);
      if (value !== null) action.searchParams.set(name, value);
    });
    const form = globalThis.document.createElement('form');
    form.method = 'post';
    form.action = action.toString();
    const field = (name, value) => {
      const input = globalThis.document.createElement('input');
      input.type = 'hidden';
      input.name = name;
      input.value = value;
      form.appendChild(input);
    };
    field('designId', designId);
    field('catalog', catalogSystemId);
    field('template', templateId);
    field('visibility', publicRead ? 'public' : 'private');
    if (title) field('title', title);
    if (state && state !== '[]') field('state', state);
    globalThis.document.body.appendChild(form);
    form.submit();
  }""",
)
private external fun navigateToNewDesignWith(
  catalogSystemId: String,
  designId: String,
  templateId: String,
  state: String,
  publicRead: Boolean,
  title: String,
  carried: String,
)

/** See [canonicalizeUiBuilderUrl]: one list of identity keys, read by both rewrites. */
internal fun navigateToNewDesign(
  catalogSystemId: String,
  designId: String,
  templateId: String,
  state: String,
  publicRead: Boolean = false,
  /** The display title; empty leaves the server's default (the template's own). */
  title: String = "",
) =
  navigateToNewDesignWith(
    catalogSystemId = catalogSystemId,
    designId = designId,
    templateId = templateId,
    state = state,
    publicRead = publicRead,
    title = title,
    carried = DESIGN_URL_IDENTITY_KEYS.joinToString(","),
  )

@JsFun(
  """() => globalThis.open('https://github.com/yschimke/compose-ui-builder/blob/main/docs/UI_BUILDER_GETTING_STARTED.md', '_blank', 'noopener,noreferrer')""",
)
internal external fun openUiBuilderGuide()

/**
 * A credential-free handoff: the agent asks for its own scoped grant instead of inheriting the
 * browser session.
 *
 * Agent-agnostic. Agents can't add MCP servers mid-session, so the prompt names the server
 * `compose-preview-catalog` (as the landing page, `.mcp.json` and the `compose-catalogs` plugin do)
 * and asks the agent to stop and request setup if it is missing.
 *
 * The landing page's Get started section (`site/index.html`) quotes this prompt; change it there
 * too.
 */
internal fun agentUiBuilderPrompt(
  mcpEndpoint: String,
  designUrl: String,
  designId: String,
  includeSetup: Boolean = true,
  instructions: String = "",
  pageOrigin: String? = null,
): String {
  val sameServer = sameServerNote(mcpEndpoint, pageOrigin)
  val handoff =
    if (!includeSetup)
      """
  Work with the Compose UI Builder design `$designId`:
  $designUrl

  Use `$UI_BUILDER_MCP_SERVER_NAME` at $mcpEndpoint$sameServer and follow the `compose-ui-builder` skill. If setup is missing, see $AGENT_SETUP_URL. Read the design and comments before editing, then verify the Compose export.
  """
        .trimIndent()
    else
      """
  Work with the Compose UI Builder design `$designId`:
  $designUrl

  Use the `$UI_BUILDER_MCP_SERVER_NAME` MCP server, $mcpEndpoint$sameServer. If your tools do not include it, stop and ask me to add it and restart this session, for example:
  claude mcp add --transport http $UI_BUILDER_MCP_SERVER_NAME $mcpEndpoint

  Set up your agent and install the `compose-ui-builder` skill using $AGENT_SETUP_URL (Claude, Codex, Antigravity or Other). The canonical skill is https://github.com/yschimke/skills/tree/main/skills/compose-ui-builder; follow its collaboration and MCP guidance.

  Request `ui-builder-read`, `ui-builder-write`, and `ui-builder-export` through the server's agent-access flow. Do not put a bearer token in a URL, command line, repository, or chat. Once approved, read the design and its comments before editing; use its current revision as `baseRevision`, make edits with `ui_builder_apply`, then check the Compose export with `ui_builder_export`. Report the design URL and revision after each visible step.
  """
        .trimIndent()
  return handoff + if (instructions.isBlank()) "" else "\n\n${instructions.trim()}"
}

/**
 * The MCP endpoint a handoff names: the design's recorded home server when it is a server home for
 * this same design, otherwise the page's own origin. A host can be reached under more than one name
 * (ha.coo.ee and preview.coo.ee are one server), and the home is the name the design was saved
 * under, so an agent that already has that server configured needs no second guess.
 */
internal fun agentMcpEndpoint(
  home: UiBuilderDocumentHome?,
  designId: String,
  pageOrigin: String,
): String {
  val origin =
    (home as? UiBuilderDocumentHome.Server)
      ?.takeIf { it.designId == designId }
      ?.url
      ?.let(::httpOrigin) ?: pageOrigin.trimEnd('/')
  return "$origin/mcp"
}

/** The scheme, host and port of an http(s) URL, or null for anything else. */
internal fun httpOrigin(url: String): String? {
  val match = Regex("""^(https?://[^/?#\s]+)""", RegexOption.IGNORE_CASE).find(url.trim())
  return match?.groupValues?.get(1)?.lowercase()
}

/** ` (the same server as <page origin>)` when the endpoint's origin is not the page's. */
private fun sameServerNote(mcpEndpoint: String, pageOrigin: String?): String {
  val page = pageOrigin?.let(::httpOrigin) ?: return ""
  val endpoint = httpOrigin(mcpEndpoint) ?: return ""
  return if (endpoint == page) "" else " (this is the same server as $page)"
}

/**
 * The MCP server name every setup path uses for a compose-preview host; see [agentUiBuilderPrompt].
 */
internal const val UI_BUILDER_MCP_SERVER_NAME: String = "compose-preview-catalog"

/**
 * Leave for the host's index of every design this account may open, carrying the identity query
 * (needed on token-gated hosts).
 */
@JsFun(
  """(path, carried) => {
    const current = new URL(globalThis.location.href);
    const next = new URL(path, current.origin);
    carried.split(',').forEach((name) => {
      const value = current.searchParams.get(name);
      if (value !== null) next.searchParams.set(name, value);
    });
    globalThis.location.assign(next.toString());
  }""",
)
private external fun navigateToDesignsIndexWith(path: String, carried: String)

internal fun navigateToDesignsIndex() =
  navigateToDesignsIndexWith(
    uiBuilderPagePath(uiBuilderBasePath, UI_BUILDER_DESIGNS_SEGMENT),
    DESIGN_URL_IDENTITY_KEYS.joinToString(","),
  )

/**
 * An epoch millisecond in the reader's locale; formatting is left to the browser since common code
 * has no locale or time zone.
 */
@JsFun("""(millis) => new Date(millis).toLocaleString()""")
internal external fun formatLocalDateTime(millis: Double): String

/** Open one design by id, which is the home screen's row press. */
@JsFun(
  """(path, carried) => {
    const current = new URL(globalThis.location.href);
    const next = new URL(path, current.origin);
    carried.split(',').forEach((name) => {
      const value = current.searchParams.get(name);
      if (value !== null) next.searchParams.set(name, value);
    });
    globalThis.location.assign(next.toString());
  }""",
)
private external fun navigateToDesignWith(path: String, carried: String)

internal fun navigateToDesign(designId: String) =
  navigateToDesignWith(
    designPageAddress(uiBuilderBasePath, designId),
    DESIGN_URL_IDENTITY_KEYS.joinToString(","),
  )

/**
 * Start a new design as a copy of an existing one: the same POST/Redirect/GET the New design form
 * uses, against the copy route, so the copy's permalink is what ends up in the address bar.
 */
@JsFun(
  """(sourceDesignId, designId, carried) => {
    const current = new URL(globalThis.location.href);
    const action = new URL('/ui-builder/designs/copy', current.origin);
    carried.split(',').forEach((name) => {
      const value = current.searchParams.get(name);
      if (value !== null) action.searchParams.set(name, value);
    });
    const form = globalThis.document.createElement('form');
    form.method = 'post';
    form.action = action.toString();
    const field = (name, value) => {
      const input = globalThis.document.createElement('input');
      input.type = 'hidden';
      input.name = name;
      input.value = value;
      form.appendChild(input);
    };
    field('sourceDesignId', sourceDesignId);
    field('designId', designId);
    globalThis.document.body.appendChild(form);
    form.submit();
  }""",
)
private external fun navigateToCopyDesignWith(
  sourceDesignId: String,
  designId: String,
  carried: String,
)

internal fun navigateToCopyDesign(sourceDesignId: String, designId: String) =
  navigateToCopyDesignWith(
    sourceDesignId,
    designId,
    DESIGN_URL_IDENTITY_KEYS.joinToString(","),
  )

@JsFun(
  """(name, fallback) => {
    const value = new URLSearchParams(globalThis.location.search).get(name);
    return value === null ? fallback : value;
  }""",
)
private external fun liveConfigValue(name: String, fallback: String): String

@JsFun("(name) => new URLSearchParams(globalThis.location.search).has(name)")
private external fun liveConfigPresent(name: String): Boolean

@JsFun(
  """(name) => {
    const value = new URLSearchParams(globalThis.location.search).get(name);
    return value === '1' || value === 'true';
  }""",
)
private external fun liveConfigFlag(name: String): Boolean

/**
 * A per-page nonce for operation ids, generated **without requiring a secure context**.
 * `crypto.randomUUID` is missing on plain-HTTP origins (e.g. LAN hosts), so fall back to
 * `crypto.getRandomValues`, then `Math.random`: ids need only be unique within a page.
 */
@JsFun(
  """() => {
  const crypto = globalThis.crypto;
  if (crypto && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  if (crypto && typeof crypto.getRandomValues === 'function') {
    const bytes = new Uint8Array(16);
    crypto.getRandomValues(bytes);
    return Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
  }
  return 'nonce-' + Date.now().toString(16) + '-' + Math.random().toString(16).slice(2);
}""",
)
private external fun livePageNonce(): String

internal fun browserNowMillis(): Long = browserNow().toLong()

@JsFun("() => Date.now()") private external fun browserNow(): Double

/**
 * The page has settled: the harness's signal (`data-ui-builder-ready`), and the moment the boot
 * screen gives way to the editor.
 */
internal fun markReady() {
  markReadyAttribute()
  dismissBootScreen()
  recordEditorStartupReady()
}

@JsFun("() => document.documentElement.setAttribute('data-ui-builder-ready', 'true')")
private external fun markReadyAttribute()

@JsFun("(key, json) => { (globalThis.__uiBuilderUndrawn ??= {})[key] = JSON.parse(json); }")
private external fun publishUndrawn(key: String, json: String)

/**
 * Takes away the boot screen `index.html` draws before any script runs. Done here (not in
 * `ui-builder-boot.js`) so a CSP that blocks that script still works; idempotent.
 *
 * Removed at once, not faded: [markReady] calls this in the same task that sets the ready
 * attribute, so visual harnesses screenshotting after ready never capture a half-faded boot screen.
 */
@JsFun(
  """() => {
  globalThis.composeUiBuilderBoot?.done();
  document.getElementById('ui-builder-boot')?.remove();
}""",
)
internal external fun dismissBootScreen()

/** Startup milestones are optional in embedded hosts that do not ship the boot script. */
@JsFun("(name) => globalThis.composeUiBuilderBoot?.mark?.(name)")
private external fun recordStartupMark(name: String)

// Ready means the editor host is installed. Two animation frames provide a paint opportunity;
// the pinned preview's validated `rendered` reply is measured separately, not inferred from it.
@JsFun(
  """() => {
    const boot = globalThis.composeUiBuilderBoot;
    if (!boot?.mark || !globalThis.__uiBuilderStartup ||
        globalThis.__uiBuilderStartup.marks['editor-ready'] !== undefined) return;
    boot.mark('editor-ready');
    requestAnimationFrame(() => requestAnimationFrame(() => boot.mark('editor-paint-opportunity')));
  }""",
)
private external fun recordEditorStartupReady()

/** What the boot screen says the editor is doing, until [dismissBootScreen]. */
@JsFun("(text) => globalThis.composeUiBuilderBoot?.phase(text)")
internal external fun bootPhase(text: String)

@JsFun(
  """(kind, revision, sequence) => {
    const state = globalThis.__uiBuilderPerformance || {
      schema: 'compose-ui-builder-performance/v1',
      protocolReceipts: [], authoritativeReceipts: [], canvasApplies: [], cleanRenders: [], phases: []
    };
    state.protocolReceipts.push({ kind, revision, sequence, receivedAtMs: performance.now() });
    if (state.protocolReceipts.length > 512) state.protocolReceipts.shift();
    globalThis.__uiBuilderPerformance = state;
  }""",
)
internal external fun recordProtocolReceipt(kind: String, revision: Int, sequence: Long)

@JsFun(
  """(revision, sequence) => {
    const state = globalThis.__uiBuilderPerformance || {
      schema: 'compose-ui-builder-performance/v1',
      protocolReceipts: [], authoritativeReceipts: [], canvasApplies: [], cleanRenders: [], phases: []
    };
    state.authoritativeReceipts.push({
      revision, sequence, receivedAtMs: performance.now(), consumed: false
    });
    if (state.authoritativeReceipts.length > 512) state.authoritativeReceipts.shift();
    globalThis.__uiBuilderPerformance = state;
  }""",
)
internal external fun recordAuthoritativeReceipt(revision: Int, sequence: Long)

@JsFun("() => performance.now()") internal external fun monotonicNow(): Double

@JsFun(
  """(name, revision, startedAtMs, completedAtMs) => {
    const state = globalThis.__uiBuilderPerformance;
    if (!state) return;
    state.phases = state.phases || [];
    state.phases.push({
      name, revision, startedAtMs, completedAtMs, durationMs: completedAtMs - startedAtMs
    });
    if (state.phases.length > 512) state.phases.shift();
  }""",
)
internal external fun recordPerformancePhase(
  name: String,
  revision: Int,
  startedAtMs: Double,
  completedAtMs: Double,
)

@JsFun(
  """(structurallyValid, wasmRenderable, pendingIds) => {
    globalThis.__uiBuilderCapabilityValidation = {
      structurallyValid,
      wasmRenderable,
      plannedOrUnsupportedComponentIds: pendingIds ? pendingIds.split(',') : []
    };
  }""",
)
internal external fun publishCapabilityDiagnostics(
  structurallyValid: Boolean,
  wasmRenderable: Boolean,
  pendingIds: String,
)

@JsFun(
  """(actorIdsJson, selectionsJson) => {
    globalThis.__uiBuilderPresence = {
      actorIds: JSON.parse(actorIdsJson),
      selections: JSON.parse(selectionsJson)
    };
    document.documentElement.dataset.uiBuilderCollaborators = String(globalThis.__uiBuilderPresence.actorIds.length);
  }""",
)
internal external fun publishPresenceManifest(actorIds: String, selections: String)

@JsFun(
  """(state) => {
    globalThis.__uiBuilderSocketState = state;
    document.documentElement.dataset.uiBuilderSocketState = state;
  }""",
)
internal external fun publishSocketState(state: String)

@JsFun(
  """(json) => {
    const manifest = JSON.parse(json);
    const token = (globalThis.__uiBuilderInspectionToken || 0) + 1;
    globalThis.__uiBuilderInspectionToken = token;
    manifest.generation.completed = false;
    globalThis.__uiBuilderInspection = manifest;
    let canvasApplied = false;
    const settle = (frames) => requestAnimationFrame(() => {
      const performanceState = globalThis.__uiBuilderPerformance;
      if (performanceState && !canvasApplied) {
        canvasApplied = true;
        const receipt = [...performanceState.authoritativeReceipts]
          .reverse()
          .find((candidate) =>
            candidate.revision === manifest.documentRevision && !candidate.consumed
          );
        if (receipt) {
          receipt.consumed = true;
          const completedAtMs = performance.now();
          performanceState.canvasApplies.push({
            revision: manifest.documentRevision,
            receiptAtMs: receipt.receivedAtMs,
            completedAtMs,
            latencyMs: completedAtMs - receipt.receivedAtMs
          });
          if (performanceState.canvasApplies.length > 512) performanceState.canvasApplies.shift();
        }
      }
      if (globalThis.__uiBuilderInspectionToken !== token) return;
      if (frames > 1) {
        settle(frames - 1);
        return;
      }
      manifest.generation.completed = true;
      globalThis.__uiBuilderInspection = manifest;
      document.documentElement.dataset.uiBuilderInspectionGeneration = manifest.generation.key;
      if (performanceState) {
        const completedAtMs = performance.now();
        const cleanRender = {
          revision: manifest.documentRevision,
          completedAtMs,
          generationKey: manifest.generation.key
        };
        performanceState.cleanRenders.push(cleanRender);
        if (performanceState.cleanRenders.length > 512) performanceState.cleanRenders.shift();
        if (!performanceState.interactive) performanceState.interactive = cleanRender;
      }
    });
    settle(manifest.generation.stabilityFrames);
  }""",
)
internal external fun publishInspection(json: String)

internal val inspectionJson = Json { encodeDefaults = true }

/**
 * Compose reports node bounds synchronously for every laid-out node; publishing the full manifest
 * per callback blocks rendering. Yielding once coalesces the burst while keeping the latest
 * snapshot; [publishInspection] places the canvas marker after the next animation frame.
 */
internal class CoalescingInspectionPublisher(private val scope: CoroutineScope) {
  private var pending: UiBuilderInspectionCollector? = null
  private var job: Job? = null

  fun offer(collector: UiBuilderInspectionCollector, revision: Int) {
    pending = collector
    if (job?.isActive == true) return
    val invalidatedAt = monotonicNow()
    recordPerformancePhase(
      name = "inspectionInvalidated",
      revision = revision,
      startedAtMs = invalidatedAt,
      completedAtMs = invalidatedAt,
    )
    job = scope.launch {
      yield()
      val latest = pending ?: return@launch
      pending = null
      val startedAt = monotonicNow()
      val snapshot = latest.snapshot()
      val encoded = inspectionJson.encodeToString(snapshot)
      recordPerformancePhase(
        name = "inspectionEncode",
        revision = snapshot.documentRevision,
        startedAtMs = startedAt,
        completedAtMs = monotonicNow(),
      )
      publishInspection(encoded)
    }
  }

  fun publish(snapshot: UiBuilderInspectionSnapshot) {
    publishInspection(inspectionJson.encodeToString(snapshot))
  }
}

internal fun publishEditorState(state: UiBuilderEditorState) {
  val selectedText =
    state.selectedNodeId
      ?.let(state.document.nodes::get)
      ?.properties
      ?.get("text")
      ?.jsonObject
      ?.get("value")
      ?.jsonPrimitive
      ?.contentOrNull
      .orEmpty()
  val selectedIconKey =
    state.selectedNodeId
      ?.let(state.document.nodes::get)
      ?.properties
      ?.get("iconKey")
      ?.jsonObject
      ?.get("value")
      ?.jsonPrimitive
      ?.contentOrNull
      .orEmpty()
  val mainBackgroundChildren =
    state.document.nodes["main-background"]?.slots?.get("children").orEmpty().joinToString(",")
  val outcome =
    when (state.lastOutcome) {
      null -> "idle"
      is CommandOutcome.Accepted -> "accepted"
      is CommandOutcome.Rejected -> "rejected:${state.lastOutcome.code}"
    }
  val rejection = state.lastOutcome as? CommandOutcome.Rejected
  val environment = state.document.screenEnvironmentSettings()
  publishEditorManifest(
    revision = state.document.revision,
    nodeCount = state.document.nodes.size,
    selectedNodeId = state.selectedNodeId.orEmpty(),
    catalogQuery = state.catalogQuery,
    operationSequence = state.operationSequence,
    outcome = outcome,
    selectedText = selectedText,
    selectedIconKey = selectedIconKey,
    mainBackgroundChildren = mainBackgroundChildren,
    documentHash = sha256Hex(canonicalDocument(state.document)),
    outcomeNodeId = rejection?.nodeId.orEmpty(),
    outcomeField = rejection?.field.orEmpty(),
    outcomeMessage = rejection?.message.orEmpty(),
    widthDp = environment.widthDp,
    heightDp = environment.heightDp,
    density = environment.density,
    fontScale = environment.fontScale,
    locale = environment.locale,
    theme = environment.theme.wireValue,
    layoutDirection = environment.layoutDirection.wireValue,
  )
}

@JsFun(
  """(revision, nodeCount, selectedNodeId, catalogQuery, operationSequence, outcome, selectedText, selectedIconKey, mainBackgroundChildren, documentHash, outcomeNodeId, outcomeField, outcomeMessage, widthDp, heightDp, density, fontScale, locale, theme, layoutDirection) => {
    globalThis.__uiBuilderEditor = {
      revision,
      nodeCount,
      selectedNodeId,
      catalogQuery,
      operationSequence,
      outcome,
      selectedText,
      selectedIconKey,
      mainBackgroundChildren: mainBackgroundChildren ? mainBackgroundChildren.split(',') : [],
      documentHash,
      outcomeNodeId,
      outcomeField,
      outcomeMessage,
      environment: { widthDp, heightDp, density, fontScale, locale, theme, layoutDirection }
    };
    document.documentElement.dataset.uiBuilderEditorRevision = String(revision);
  }""",
)
private external fun publishEditorManifest(
  revision: Int,
  nodeCount: Int,
  selectedNodeId: String,
  catalogQuery: String,
  operationSequence: Int,
  outcome: String,
  selectedText: String,
  selectedIconKey: String,
  mainBackgroundChildren: String,
  documentHash: String,
  outcomeNodeId: String,
  outcomeField: String,
  outcomeMessage: String,
  widthDp: Int,
  heightDp: Int,
  density: Double,
  fontScale: Double,
  locale: String,
  theme: String,
  layoutDirection: String,
)

@JsFun(
  """(sourceWidthDp, sourceHeightDp, scale) => {
    globalThis.__uiBuilderEditorCanvas = {
      ...(globalThis.__uiBuilderEditorCanvas || {}), sourceWidthDp, sourceHeightDp, scale
    };
  }""",
)
internal external fun publishEditorCanvasMetrics(
  sourceWidthDp: Int,
  sourceHeightDp: Int,
  scale: Float,
)

internal fun publishEditorCanvasBounds(bounds: androidx.compose.ui.geometry.Rect) {
  publishEditorCanvasBoundsValues(bounds.left, bounds.top, bounds.right, bounds.bottom)
}

@JsFun(
  """(left, top, right, bottom) => {
    const current = globalThis.__uiBuilderEditorCanvas || {};
    globalThis.__uiBuilderEditorCanvas = {
      ...current,
      bounds: { left, top, right, bottom, width: right - left, height: bottom - top }
    };
  }""",
)
private external fun publishEditorCanvasBoundsValues(
  left: Float,
  top: Float,
  right: Float,
  bottom: Float,
)

@JsFun(
  """(hovered, label) => {
    globalThis.__uiBuilderEditorDropTarget = { hovered, label };
  }""",
)
internal external fun publishEditorDropTarget(hovered: Boolean, label: String)

/**
 * The component packs remembered as on for [catalogSystemId], from this browser's storage. Per
 * catalog and per browser since it is a personal preference; absent or refusing storage reads as
 * nothing remembered.
 */
internal fun readEnabledPacks(catalogSystemId: String): Set<String> =
  readBrowserSetting(enabledPacksKey(catalogSystemId))
    .split(',')
    .map(String::trim)
    .filterTo(mutableSetOf(), String::isNotEmpty)

internal fun writeEnabledPacks(catalogSystemId: String, packs: Set<String>) {
  writeBrowserSetting(enabledPacksKey(catalogSystemId), packs.sorted().joinToString(","))
}

private fun enabledPacksKey(catalogSystemId: String): String = "ui-builder.packs.$catalogSystemId"

/**
 * Whether the preview draws designs on approximate Wear watches for [catalogSystemId], remembered
 * like [readEnabledPacks]. Off unless this browser turned it on.
 */
internal fun readWearScreenPanes(catalogSystemId: String): Boolean =
  readBrowserSetting(wearScreenPanesKey(catalogSystemId)) == "on"

internal fun writeWearScreenPanes(catalogSystemId: String, on: Boolean) {
  writeBrowserSetting(wearScreenPanesKey(catalogSystemId), if (on) "on" else "")
}

private fun wearScreenPanesKey(catalogSystemId: String): String =
  "ui-builder.wear-panes.$catalogSystemId"

/**
 * The reader's pins for a catalog, or null while they have never said. A marker separates "never
 * said" from "unpinned everything", so unstarring all defaults sticks across reloads.
 */
internal fun readPinnedComponents(catalogSystemId: String): Set<String>? {
  val stored = readBrowserSetting(pinnedComponentsKey(catalogSystemId))
  if (!stored.startsWith(PINNED_MARKER)) return null
  return stored
    .removePrefix(PINNED_MARKER)
    .split(',')
    .map(String::trim)
    .filterTo(mutableSetOf(), String::isNotEmpty)
}

internal fun writePinnedComponents(catalogSystemId: String, pins: Set<String>?) {
  writeBrowserSetting(
    pinnedComponentsKey(catalogSystemId),
    PINNED_MARKER + pins.orEmpty().sorted().joinToString(","),
  )
}

private const val PINNED_MARKER = "v1:"

private fun pinnedComponentsKey(catalogSystemId: String): String =
  "ui-builder.pins.$catalogSystemId"

@JsFun(
  """(key) => {
    try {
      return globalThis.localStorage?.getItem(key) ?? '';
    } catch (e) {
      return '';
    }
  }""",
)
private external fun readBrowserSetting(key: String): String

@JsFun(
  """(key, value) => {
    try {
      if (value === '') globalThis.localStorage?.removeItem(key);
      else globalThis.localStorage?.setItem(key, value);
    } catch (e) {}
  }""",
)
private external fun writeBrowserSetting(key: String, value: String)

private const val HOME_FOLDERS_KEY = "ui-builder.home-folders.v1"

/** Tolerant read: a broken preference must never hide a server design. */
internal fun readHomeFolders(): Map<String, String> = runCatching {
  Json.decodeFromString<Map<String, String>>(readBrowserSetting(HOME_FOLDERS_KEY))
}
  .getOrDefault(emptyMap())
  .filter { (designId, folder) -> designId.matches(NEW_DESIGN_ID) && folder.isNotBlank() }

internal fun writeHomeFolders(folders: Map<String, String>) {
  writeBrowserSetting(HOME_FOLDERS_KEY, Json.encodeToString(folders))
}

/**
 * The starting point each catalog's last new design was made from, so the editor's one-click "New
 * watch face" makes another like the one open. Kept per browser: a design does not record its
 * template, and the catalog's first starting point stands in where nothing was kept.
 */
private const val LAST_TEMPLATES_KEY = "ui-builder.last-templates.v1"

internal fun readLastTemplates(): Map<String, String> = runCatching {
  Json.decodeFromString<Map<String, String>>(readBrowserSetting(LAST_TEMPLATES_KEY))
}
  .getOrDefault(emptyMap())

internal fun rememberLastTemplate(catalogSystemId: String, templateId: String) {
  val kept = readLastTemplates()
  if (kept[catalogSystemId] == templateId) return
  writeBrowserSetting(
    LAST_TEMPLATES_KEY,
    Json.encodeToString(kept + (catalogSystemId to templateId)),
  )
}

@JsFun(
  """(names) => {
    const params = new URLSearchParams(globalThis.location.search);
    const found = {};
    names.split(',').forEach((name) => {
      const value = params.get(name);
      if (value !== null) found[name] = value;
    });
    return JSON.stringify(found);
  }""",
)
private external fun readQueryValuesJson(names: String): String

/** The New design form's choices as this page's address names them; see [NewDesignLink]. */
internal fun newDesignLinkFromPage(): NewDesignLink = runCatching {
  NewDesignLink.parse(
    Json.decodeFromString<Map<String, String>>(
      readQueryValuesJson(NewDesignLink.QUERY_NAMES.joinToString(",")),
    ),
  )
}
  .getOrDefault(NewDesignLink())

/** Whether this page is the create-and-open route, `<base>new?…`. */
internal fun onNewDesignRoute(): Boolean = isNewDesignRoute(locationPathname(), uiBuilderBasePath)

@JsFun(
  """(path, names, pairs) => {
    const current = new URL(globalThis.location.href);
    const next = new URL(current.toString());
    next.pathname = path;
    names.split(',').forEach((name) => next.searchParams.delete(name));
    JSON.parse(pairs).forEach(([name, value]) => next.searchParams.set(name, value));
    if (next.toString() !== current.toString()) {
      globalThis.history.replaceState(globalThis.history.state, '', next.toString());
    }
  }""",
)
private external fun replaceNewDesignQuery(path: String, names: String, pairs: String)

/**
 * Puts the form's choices in the address bar of the home page, without a history entry, so a copied
 * URL reopens the form as it is. Other query values (identity, `catalog`) are kept; a `/new` route
 * that could not create is turned back into the home page.
 */
internal fun writeNewDesignLink(link: NewDesignLink) =
  replaceNewDesignQuery(
    uiBuilderBasePath,
    NewDesignLink.QUERY_NAMES.joinToString(","),
    Json.encodeToString(link.toQueryPairs().map { (name, value) -> listOf(name, value) }),
  )

/**
 * What the status line calls this session: live against the server, or this browser's own copy. A
 * local session that is also offline is labelled so, since its palette is a remembered catalog.
 */
internal fun sessionModeLabel(config: LiveSessionConfig, session: BrowserLocalSession?): String =
  when {
    !config.localStorage -> "Live"
    session?.offline == true -> "This browser · offline"
    else -> "This browser"
  }

/**
 * Seeds one design into this browser, or says why it could not be. Uses [UiBuilderNewDesignSeed]
 * with the validated published documents stored under the remembered catalog pin.
 */
internal suspend fun createLocalDesign(
  session: BrowserLocalSession,
  catalogs: List<CatalogCapabilityV1>,
  catalogSystemId: String,
  designId: String,
  templateId: String,
  state: List<NewDesignState>,
  /** The display title; blank keeps the template's own. */
  title: String = "",
): String? {
  val catalog =
    catalogs.firstOrNull { it.benchmark.catalogSystemId == catalogSystemId }
      ?: return "this browser has no stored $catalogSystemId catalog to pin a new design to"
  val document =
    try {
      val published = session.templates.load(catalog) { fetchCatalogTemplates(catalog) }
      UiBuilderNewDesignSeed.document(
          designId = designId,
          templateId = templateId,
          catalogPin =
            CatalogReferenceV1(
              catalogSystemId,
              catalog.benchmark.catalogRevision,
              "candidate",
              catalog.benchmark.nativeRuntimeId,
            ),
          published = published,
          state = state,
        )
        .let { seeded ->
          title.trim().takeIf { it.isNotEmpty() }?.let { seeded.copy(title = it) } ?: seeded
        }
    } catch (failure: Exception) {
      return failure.message ?: "the design could not be seeded"
    }
  val response = session.service.create(document)
  return (response as? ErrorResponseV1)?.error?.message
}

/**
 * Copies a server design this caller may read but not write into this browser, as [newDesignId].
 * Null on success, else why the browser would not keep it.
 */
internal fun forkDesignIntoBrowser(
  wire: DesignDocumentV1,
  catalogSystemId: String,
  newDesignId: String,
): String? {
  val store = LocalDesignStore(BrowserLocalDesignStorage())
  if (store.read(newDesignId) != null) {
    return "this browser already holds a design called $newDesignId"
  }
  return try {
    store.write(
      localCopyRecord(
        document = wire.toRendererDocument(),
        documentDigest = wire.canonicalDocumentHash(),
        catalogSystemId = catalogSystemId,
        newDesignId = newDesignId,
        server = pageOrigin(),
        nowEpochMillis = browserNowMillis(),
      ),
    )
    null
  } catch (failure: LocalDesignStorageException) {
    failure.message ?: "this browser refused to store the copy"
  }
}

/**
 * Copies the design the server is serving into this browser, with the fork point it forked at.
 * Digest and document come from the same answer (the server's `documentHash`), so the fork claim is
 * checkable later. Refuses an id this browser already holds.
 */
internal fun takeDesignOffline(
  wire: DesignDocumentV1,
  catalogSystemId: String,
  sequence: Long,
): String? {
  val store = LocalDesignStore(BrowserLocalDesignStorage())
  if (store.read(wire.id) != null) {
    return "this browser already holds a design called ${wire.id}"
  }
  val document = wire.toRendererDocument()
  return try {
    store.write(
      localCheckoutRecord(
        document = document,
        documentDigest = wire.canonicalDocumentHash(),
        catalogSystemId = catalogSystemId,
        sequence = sequence,
        server = pageOrigin(),
        nowEpochMillis = browserNowMillis(),
      ),
    )
    null
  } catch (failure: LocalDesignStorageException) {
    failure.message ?: "this browser refused to store the design"
  }
}

/** The status line a sync leaves behind: never silent, and never only "done". */
internal fun syncStatus(result: LocalSyncResult): String =
  when (result) {
    is LocalSyncResult.NotLinked ->
      "This design was made in this browser, so there is nothing to sync it into — publish it as a new design instead"
    is LocalSyncResult.ForkPointGone ->
      "Sync refused · the server no longer keeps revision ${result.revision}, which this copy forked from — publish it as a new design instead"
    is LocalSyncResult.ForkPointDisagrees ->
      "Sync refused · revision ${result.revision} on the server is not the document this copy forked from"
    is LocalSyncResult.Unreachable -> "Sync failed · ${result.message} — nothing was sent"
    is LocalSyncResult.Refused -> "Sync refused · ${result.code}: ${result.message}"
    is LocalSyncResult.Replayed ->
      (if (result.report.complete) "Synced · " else "Synced in part · ") + result.report.summary()
  }

/** The operations fixture every new design reads its environment from, beside the Wasm bundle. */
internal const val LOCAL_COMMENTS_UNAVAILABLE =
  "Comments need the server. This design is kept in this browser, so there is nobody to discuss it with yet."

internal const val LOCAL_REFERENCE_UNAVAILABLE =
  "Reference pictures need the server. This design is kept in this browser, which has room for the document but not for screenshots."

internal const val LOCAL_NATIVE_RENDER_UNAVAILABLE =
  "A native render is drawn by the server from the stored design, and this design is kept in this browser."

/** `#rrggbbaa`, the CSS form of a Compose colour. */
private fun Color.toCssColor(): String {
  val argb = toArgb()
  val rgba = (argb shl 8) or ((argb ushr 24) and 0xFF)
  return "#" + rgba.toUInt().toString(16).padStart(8, '0')
}

@JsFun(
  """(path) => {
  const url = new URL(globalThis.location.href);
  url.pathname = path;
  url.hash = '';
  globalThis.location.assign(url.toString());
}""",
)
private external fun openDesignSharingAt(path: String)

internal fun openDesignSharing(design: String) =
  openDesignSharingAt(uiBuilderPagePath(uiBuilderBasePath, design, "access"))

/** Yield through a browser paint before starting optional work after a design's first layout. */
internal suspend fun awaitBrowserPaintOpportunity(): Unit =
  suspendCancellableCoroutine { continuation ->
    afterBrowserPaint { if (continuation.isActive) continuation.resume(Unit) }
  }

@JsFun(
  """(ready) => {
  let done = false;
  const finish = () => { if (!done) { done = true; clearTimeout(timer); ready(); } };
  // Hidden tabs can suspend animation frames. They must still finish background initialization.
  const timer = setTimeout(finish, 250);
  requestAnimationFrame(() => requestAnimationFrame(finish));
}""",
)
private external fun afterBrowserPaint(ready: () -> Unit)

/**
 * Retitles a server design through `PUT /api/ui-builder/v1/designs/{designId}/title`, the HTTP face
 * of the server's `RenameDesign` (as `ui_builder_rename_design` is for agents). The id never
 * changes. Null once stored, else the server's sentence for why not.
 */
internal suspend fun renameServerDesign(designId: String, title: String): String? {
  val encoded =
    try {
      awaitCommentString(
        commentFetch(
          "PUT",
          sameOriginRequestUrl("/api/ui-builder/v1/designs/${encodeUriComponent(designId)}/title"),
          kotlinx.serialization.json
            .buildJsonObject { put("title", kotlinx.serialization.json.JsonPrimitive(title)) }
            .toString(),
          true,
        ),
      )
    } catch (failure: Exception) {
      return failure.message ?: "the server could not be reached"
    }
  return ee.schimke.composeai.uibuilder.editor.renameRefusal(encoded)
}

/**
 * Starts a real watch-face runtime session for [designId] with the editor's own exported WFF, and
 * returns the tab to open. A refusal (runtime missing, not signed in, ...) comes back as the host's
 * own words, never as an error about the design.
 *
 * Asks for an asynchronous start: a host that supports it answers `202` at once with the first
 * stage, and the socket then reports each stage up to the first frame
 * (compose-preview-server #2016). An older host ignores `async` and answers `201` once the session
 * is live, without a stage; the pane then waits for the first frame as it always did.
 */
internal suspend fun requestWatchFacePreview(
  designId: String,
  wffXml: String,
  revision: Long? = null,
): UiBuilderWatchFaceStart {
  val response =
    BrowserUiBuilderHttpTransport()
      .post(
        UiBuilderHttpRequest(
          endpoint =
            "/api/ui-builder/v1/designs/$designId/dwf-preview" +
              (revision?.let { "?revision=$it" } ?: ""),
          contentType = "application/json",
          body =
            nativePreviewJson.encodeToString(
              WatchFaceStartBody.serializer(),
              WatchFaceStartBody(wffXml, async = true),
            ),
        ),
      )
  // The host's flag is off: not a failure, the pane's turned-off state.
  if (response.statusCode == 503 && WATCH_FACE_NATIVE_PREVIEW_DISABLED in response.body) {
    return UiBuilderWatchFaceStart(disabled = true)
  }
  return when (response.statusCode) {
    201,
    202 ->
      nativePreviewJson.decodeFromString(WatchFaceStarted.serializer(), response.body).let {
        // The same session the tab shows, drawn inline too.
        watchFaceStartOf(
          it.pagePath,
          it.socketPath,
          stage = UiBuilderWatchFaceStage.of(response.body),
          release =
            it.sessionId?.takeIf(String::isNotBlank)?.let { session ->
              {
                releaseWatchFaceSession(
                  sameOriginRequestUrl(
                    "/api/ui-builder/v1/designs/${encodeUriComponent(designId)}/dwf-preview/" +
                      encodeUriComponent(session),
                  ),
                )
              }
            },
          staleness =
            it.sessionId?.takeIf(String::isNotBlank)?.let { session ->
              { requestWatchFaceSessionStale(designId, session) }
            },
        ) { socketPath ->
          val stream = BrowserNativeStream(sessionSocketUrl(socketPath))
          WatchFaceSocket(stream, stream::sendControls)
        }
      }
    401,
    403 ->
      UiBuilderWatchFaceStart(
        failure =
          "Sign in with an account that can export designs to start the real watch-face runtime.",
      )
    else ->
      UiBuilderWatchFaceStart(
        failure = runCatching {
            nativePreviewJson
              .decodeFromString(WatchFaceRefusal.serializer(), response.body)
              .reasons
              .joinToString(" ")
          }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: "the host answered ${response.statusCode} to a watch-face preview request",
      )
  }
}

@kotlinx.serialization.Serializable
private class WatchFaceStartBody(
  val wffXml: String,
  /** Answer `202` at once and report stages; an older host ignores it. */
  val async: Boolean,
)

@kotlinx.serialization.Serializable
private class WatchFaceStarted(
  val pagePath: String,
  val socketPath: String,
  val sessionId: String? = null,
)

/**
 * Frees a watch-face session's runtime slot. Fire and forget, and `keepalive` so it still goes out
 * when the pane closes with the page: the host releases a socket-less session within a minute
 * anyway, this only makes it immediate.
 */
@JsFun(
  """(url) => {
    try {
      fetch(url, { method: 'DELETE', credentials: 'same-origin', keepalive: true }).catch(() => {});
    } catch (e) {}
  }""",
)
private external fun releaseWatchFaceSession(url: String)

@kotlinx.serialization.Serializable
private class WatchFaceRefusal(val reasons: List<String> = emptyList())

/**
 * Why the host's real watch-face runtime cannot run, as `CODE: reason`, or null when it can. The
 * status route is read-gated like the design itself; a failed read is no reason either way.
 */
internal suspend fun requestWatchFaceRuntimeStatus(designId: String): String? {
  val body = fetchText("/api/ui-builder/v1/designs/$designId/dwf-preview/status")
  val status = nativePreviewJson.decodeFromString(WatchFaceStatus.serializer(), body)
  // Switched off by the host's flag: the code alone, which the pane reads as its turned-off state.
  if (!status.enabled || watchFaceNativePreviewDisabled(status.code))
    return WATCH_FACE_NATIVE_PREVIEW_DISABLED
  if (status.available) return null
  return listOfNotNull(status.code, status.reason).joinToString(": ").ifBlank {
    "the watch-face runtime is not available on this host"
  }
}

/**
 * Whether the design has moved past [session]'s revision, as the host's status reports it (`stale`,
 * beside `revision` and `currentRevision`), or null from a host that does not say. Read-only: it
 * never starts or repackages a session.
 */
internal suspend fun requestWatchFaceSessionStale(designId: String, session: String): Boolean? {
  val body =
    fetchText(
      "/api/ui-builder/v1/designs/${encodeUriComponent(designId)}/dwf-preview/status" +
        "?session=${encodeUriComponent(session)}",
    )
  val status = nativePreviewJson.decodeFromString(WatchFaceStatus.serializer(), body)
  return status.stale
    ?: status.revision?.let { revision -> status.currentRevision?.let { it != revision } }
}

@kotlinx.serialization.Serializable
private class WatchFaceStatus(
  /** The session's revision is behind the design's; absent from a host that does not say. */
  val stale: Boolean? = null,
  val revision: Long? = null,
  val currentRevision: Long? = null,
  val available: Boolean = false,
  /** False when the host's native-preview flag is off. */
  val enabled: Boolean = true,
  val code: String? = null,
  val reason: String? = null,
)
