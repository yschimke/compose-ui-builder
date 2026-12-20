@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package ee.schimke.composeai.uibuilder

import ee.schimke.composeai.uibuilder.export.UiBuilderDocumentHome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The pure half of the editor's URL building. On wasmJs rather than `commonTest` because
 * [catalogAssetPath] encodes through the browser's `encodeURIComponent`. The performance harness
 * covers [sameOriginRequestUrl] end to end (failing on any 401); tests here reading
 * `window.location` pin that the page's `?token=` is never copied onto a request.
 */
class BrowserRequestUrlTest {

  @Test
  fun `a catalog asset path interpolates rather than quoting its own source`() {
    assertEquals("/m3-catalog/api/previews", catalogAssetPath("m3-catalog", "/api/previews"))
    assertEquals("/remote-m3/render/hero.rc", catalogAssetPath("remote-m3", "/render/hero.rc"))
  }

  @Test
  fun `no catalog asset path contains an un-interpolated template`() {
    val path = catalogAssetPath("m3-catalog", "/render/hero.rc")

    // The specific failure, named: a `$` reaching the wire from this function means a template was
    // escaped into a literal again. No legal catalog id or route path produces one.
    assertFalse(path.contains('$'), path)
    assertFalse(path.contains("encodeUriComponent"), path)
  }

  @Test
  fun `a catalog id is encoded, so it cannot open a path of its own`() {
    // `UI_BUILDER_CATALOG_ID` keeps these out on the server side, but this function is also the
    // one that would carry such an id into a request if the rule ever loosened.
    assertEquals("/a%2Fb/api/previews", catalogAssetPath("a/b", "/api/previews"))
    assertEquals("/a%3Fb/api/previews", catalogAssetPath("a?b", "/api/previews"))
  }

  @Test
  fun `the agent prompt hands any agent a credential-free MCP design handoff`() {
    val prompt =
      agentUiBuilderPrompt(
        mcpEndpoint = "https://preview.example/mcp",
        designUrl = "https://preview.example/ui-builder/settings",
        designId = "settings",
      )

    assertTrue(
      prompt.contains("https://github.com/yschimke/skills/tree/main/skills/compose-ui-builder"),
    )
    assertTrue(prompt.contains("https://preview.example/mcp"))
    assertTrue(prompt.contains("https://preview.example/ui-builder/settings"))
    assertTrue(prompt.contains("ui-builder-read`"))
    assertTrue(prompt.contains("ui-builder-write`"))
    assertTrue(prompt.contains("ui-builder-export`"))
    assertFalse(prompt.contains("token="))
    // Named the way every setup path names it, with the setup line for an agent that lacks it.
    assertTrue(prompt.contains("`compose-preview-catalog` MCP server"))
    assertTrue(
      prompt.contains(
        "claude mcp add --transport http compose-preview-catalog https://preview.example/mcp",
      ),
    )
  }

  @Test
  fun `the handoff names the design's home server, and says it is this page's server`() {
    val home = UiBuilderDocumentHome.Server(url = "https://preview.coo.ee", designId = "garage")
    val endpoint = agentMcpEndpoint(home, "garage", pageOrigin = "https://ha.coo.ee")
    assertEquals("https://preview.coo.ee/mcp", endpoint)

    val prompt =
      agentUiBuilderPrompt(
        mcpEndpoint = endpoint,
        designUrl = "https://ha.coo.ee/ui-builder/garage",
        designId = "garage",
        pageOrigin = "https://ha.coo.ee",
      )
    assertTrue(
      prompt.contains(
        "`compose-preview-catalog` MCP server, https://preview.coo.ee/mcp " +
          "(this is the same server as https://ha.coo.ee).",
      ),
      prompt,
    )
    assertTrue(
      prompt.contains(
        "claude mcp add --transport http compose-preview-catalog https://preview.coo.ee/mcp",
      ),
      prompt,
    )
    assertFalse(prompt.contains("https://ha.coo.ee/mcp"), prompt)

    val minimal =
      agentUiBuilderPrompt(
        endpoint,
        "https://ha.coo.ee/ui-builder/garage",
        "garage",
        includeSetup = false,
        pageOrigin = "https://ha.coo.ee/",
      )
    assertTrue(minimal.contains("(this is the same server as https://ha.coo.ee)"), minimal)
  }

  @Test
  fun `the handoff falls back to the page origin without a matching server home`() {
    assertEquals(
      "https://ha.coo.ee/mcp",
      agentMcpEndpoint(null, "garage", pageOrigin = "https://ha.coo.ee/"),
    )
    // A home recorded for another design (a copy's provenance) is not this design's server.
    assertEquals(
      "https://ha.coo.ee/mcp",
      agentMcpEndpoint(
        UiBuilderDocumentHome.Server("https://preview.coo.ee", "original"),
        "garage",
        pageOrigin = "https://ha.coo.ee",
      ),
    )
    assertEquals(
      "https://ha.coo.ee/mcp",
      agentMcpEndpoint(
        UiBuilderDocumentHome.Repo("designs/garage.uid"),
        "garage",
        "https://ha.coo.ee",
      ),
    )
    // A home with a path still names only its origin; the same origin adds no note.
    val endpoint =
      agentMcpEndpoint(
        UiBuilderDocumentHome.Server("https://Preview.coo.ee/ui-builder/garage", "garage"),
        "garage",
        pageOrigin = "https://preview.coo.ee",
      )
    assertEquals("https://preview.coo.ee/mcp", endpoint)
    val prompt =
      agentUiBuilderPrompt(
        endpoint,
        "https://preview.coo.ee/ui-builder/garage",
        "garage",
        pageOrigin = "https://preview.coo.ee",
      )
    assertFalse(prompt.contains("same server"), prompt)
  }

  @Test
  fun `minimal handoff keeps recovery clues and custom instructions without first time setup`() {
    val prompt =
      agentUiBuilderPrompt(
        "https://example.test/mcp",
        "https://example.test/ui-builder/sample",
        "sample",
        includeSetup = false,
        instructions = "Use brand colors",
      )
    assertTrue(prompt.contains("https://example.test/mcp"))
    assertTrue(prompt.contains("https://example.test/ui-builder/sample"))
    assertTrue(prompt.contains(AGENT_SETUP_URL))
    assertTrue(prompt.endsWith("Use brand colors"))
    assertFalse(prompt.contains("claude mcp add"))
  }

  @Test
  fun `request URLs never copy the page token`() {
    withPageQuery("?token=operator-secret&actor=github%3Aa") {
      val request = sameOriginRequestUrl("/api/ui-builder/v1/identity")
      assertFalse(request.contains("token="), request)
      assertTrue(request.endsWith("/api/ui-builder/v1/identity"), request)
      // A caller that built its own query keeps it.
      assertTrue(sameOriginRequestUrl("/x?token=explicit").endsWith("/x?token=explicit"))

      val socket = nativeStreamUrl("session", "preview")
      assertFalse(socket.contains("token="), socket)
      assertTrue(socket.contains("/session/ws/preview?codec=webp"), socket)
    }
  }

  @Test
  fun `the page token is taken out of the address bar and nothing else is`() {
    withPageQuery("?token=operator-secret&node=hero") {
      stripPageToken()
      val location = currentLocation()
      assertFalse(location.contains("token"), location)
      assertTrue(location.contains("node=hero"), location)
    }
  }

  @Test
  fun `the page token is not an identity key carried across navigations`() {
    assertFalse("token" in DESIGN_URL_IDENTITY_KEYS)
  }

  @Test
  fun `an MCP App fetches its assets and the presets its shell names, and nothing else`() {
    // live.html: the editor under /site/editor/, the presets the shell names beside the site.
    setMcpApp("https://example.test/site/editor/", "https://example.test/site/device-presets.json")
    try {
      assertEquals(
        "https://example.test/site/editor/catalog.json",
        sameOriginRequestUrl("https://example.test/site/editor/catalog.json"),
      )
      assertEquals(
        "https://example.test/site/device-presets.json",
        sameOriginRequestUrl("https://example.test/site/device-presets.json"),
      )
      assertFailsWith<Throwable> { sameOriginRequestUrl("https://example.test/site/other.json") }
    } finally {
      clearMcpApp()
    }
  }

  @Test
  fun `an unfilled presets placeholder lets nothing extra through`() {
    setMcpApp("https://example.test/editor/", "__COMPOSE_UI_BUILDER_DEVICE_PRESETS__")
    try {
      assertFailsWith<Throwable> {
        sameOriginRequestUrl("https://example.test/device-presets.json")
      }
    } finally {
      clearMcpApp()
    }
  }

  private fun withPageQuery(query: String, block: () -> Unit) {
    val original = currentLocation()
    try {
      replaceLocation(query)
      block()
    } finally {
      replaceLocation(original)
    }
  }
}

@JsFun("() => window.location.href") private external fun currentLocation(): String

@JsFun("(value) => window.history.replaceState(null, '', value)")
private external fun replaceLocation(value: String)

@JsFun(
  "(assetBase, devicePresets) => { globalThis.composeUiBuilderMcpApp = { assetBase, devicePresets }; }",
)
private external fun setMcpApp(assetBase: String, devicePresets: String)

@JsFun("() => { delete globalThis.composeUiBuilderMcpApp; }") private external fun clearMcpApp()
