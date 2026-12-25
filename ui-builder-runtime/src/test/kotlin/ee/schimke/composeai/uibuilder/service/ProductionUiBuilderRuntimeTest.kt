package ee.schimke.composeai.uibuilder.service

import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.protocol.*
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Base64
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

val ProductionUiBuilderRuntimeTest by testSuite {
  testFixture {
    object {
      val stateDirectory: Path = kotlin.io.path.createTempDirectory()
    }
  }
    .closeWith { stateDirectory.toFile().deleteRecursively() }
    .asContextForEach {
      test("catalog validation checks every supplied component argument against its property") {
        val catalogs = fixtureCatalogExecutor()
        val catalog = catalogs.listCatalogs().single()
        val placed =
          productionRuntimeDocument()
            .copy(
              roots = listOf("place"),
              nodes =
                mapOf(
                  "place" to
                    DesignNodeV1(
                      "place",
                      DESIGN_COMPONENT_INSTANCE_COMPONENT_ID,
                      component =
                        DesignComponentInstanceV1("pair", mapOf("gap" to DecimalValueV1(8.0))),
                    ),
                  "body" to
                    DesignNodeV1(
                      "body",
                      "layout/row",
                      properties = mapOf("horizontalSpacingDp" to BindingValueV1("gap")),
                    ),
                ),
              components = mapOf("pair" to DesignComponentV1("Pair", "body")),
            )
        assertNull(catalogs.validate(placed, catalog))
        val wrong =
          placed.copy(
            nodes =
              placed.nodes +
                ("place" to
                  placed.nodes
                    .getValue("place")
                    .copy(
                      component =
                        DesignComponentInstanceV1("pair", mapOf("gap" to StringValueV1("wide"))),
                    )),
          )
        assertEquals("INVALID_PROPERTY_TYPE", catalogs.validate(wrong, catalog)?.code)
        val missing =
          placed.copy(
            nodes =
              placed.nodes +
                ("place" to
                  placed.nodes
                    .getValue("place")
                    .copy(component = DesignComponentInstanceV1("pair"))),
          )
        assertEquals("INVALID_ARGUMENT_BINDING", catalogs.validate(missing, catalog)?.code)
      }

      test("packaged current m3 catalog resolves only its exact pin and validates strictly") {
        val catalogs = fixtureCatalogExecutor()
        val catalog = catalogs.listCatalogs().single()

        assertEquals("m3-catalog", catalog.benchmark.catalogSystemId)
        assertTrue(catalog.exportCapabilities.composeCode)
        assertEquals(false, catalog.exportCapabilities.svg)
        assertEquals(false, catalog.exportCapabilities.png)
        assertEquals(catalog, catalogs.resolve(productionRuntimeDocument().catalogPin))
        assertNull(
          catalogs.resolve(
            productionRuntimeDocument().catalogPin.copy(catalogRevision = "moving-main"),
          ),
          "catalog resolution must never float to the current revision",
        )
        assertNull(catalogs.validate(productionRuntimeDocument(), catalog))
        val invalid =
          productionRuntimeDocument()
            .copy(
              nodes =
                productionRuntimeDocument().nodes +
                  ("text" to
                    productionRuntimeDocument()
                      .nodes
                      .getValue("text")
                      .copy(componentId = "m3/not-real")),
            )
        assertEquals("UNKNOWN_COMPONENT", catalogs.validate(invalid, catalog)?.code)
      }

      test("host runtime ids become exact document pins without stranding the source pin") {
        val runtimeId = "m3-catalog-p2-deadbeef"
        val catalogs =
          CurrentM3UiBuilderCatalogExecutor.Builder()
            .also {
              it.published = mapOf("m3-catalog" to benchmarkCatalog())
              it.nativeRuntimeIds = mapOf("m3-catalog" to runtimeId)
            }
            .build()
        val catalog = catalogs.listCatalogs().single()
        val reference = assertNotNull(catalogs.reference(catalog))

        assertEquals(runtimeId, catalog.benchmark.nativeRuntimeId)
        assertEquals(runtimeId, reference.nativeRuntimeId)
        assertEquals(catalog, catalogs.resolve(reference))
        assertEquals(
          catalog,
          catalogs.resolve(productionRuntimeDocument().catalogPin),
          "the source pin remains an accepted migration input",
        )
        assertNull(
          catalogs.resolve(reference.copy(nativeRuntimeId = "m3-catalog-p2-other")),
          "an arbitrary runtime id must not float to the current implementation",
        )
        assertNull(
          catalogs.validate(
            productionRuntimeDocument().copy(catalogPin = reference),
            catalog,
          ),
        )
      }

      /**
       * A design may place its own components against the real packaged catalog:
       * `design/component-instance` is a document construct, not a catalog component.
       */
      test(
        "a placement of the design's own component validates against the body, not the catalog",
      ) {
        val catalogs = fixtureCatalogExecutor()
        val catalog = catalogs.listCatalogs().single()
        val placed =
          productionRuntimeDocument().let { base ->
            base.copy(
              nodes =
                base.nodes +
                  ("surface" to
                    base.nodes
                      .getValue("surface")
                      .copy(slots = mapOf("content" to listOf("text", "placed")))) +
                  ("placed" to
                    DesignNodeV1(
                      id = "placed",
                      componentId = DESIGN_COMPONENT_INSTANCE_COMPONENT_ID,
                      component = DesignComponentInstanceV1("greeting"),
                    )),
              components = mapOf("greeting" to DesignComponentV1(name = "Greeting", root = "text")),
            )
          }

        assertNull(catalogs.validate(placed, catalog))

        // The one thing that can be wrong about a placement here: naming a component the design
        // does
        // not declare. A placement of nothing draws nothing while reporting success.
        val dangling = placed.copy(components = emptyMap())
        val issue = catalogs.validate(dangling, catalog)
        assertEquals("UNKNOWN_COMPONENT", issue?.code)
        assertEquals("placed", issue?.nodeId)
      }

      /**
       * A placement is held to its body's capability, so an unexportable modifier is refused at
       * write.
       */
      test("a placement's modifiers are judged by the body it draws") {
        val catalogs = fixtureCatalogExecutor()
        val catalog = catalogs.listCatalogs().single()
        val placed = productionRuntimeDocument().withPlacement()

        assertNull(catalogs.validate(placed, catalog))

        val modified =
          placed.copy(
            nodes =
              placed.nodes +
                ("placed" to
                  placed.nodes
                    .getValue("placed")
                    .copy(
                      // `matchParentSize` is a real modifier and is not among the eighteen
                      // `m3/text`
                      // declares, so this is the exact shape the export would refuse.
                      modifiers = listOf(MatchParentSizeModifierV1),
                    )),
          )
        val issue = catalogs.validate(modified, catalog)
        assertEquals("UNKNOWN_MODIFIER", issue?.code)
        assertEquals("placed", issue?.nodeId)
      }

      /**
       * Children hung on a placement are drawn by nobody (renderer and exporter draw only the
       * body), so they are refused.
       */
      test("a placement may not hold children of its own") {
        val catalogs = fixtureCatalogExecutor()
        val catalog = catalogs.listCatalogs().single()
        val placed = productionRuntimeDocument().withPlacement()

        val withChild =
          placed.copy(
            nodes =
              placed.nodes +
                ("orphan" to
                  DesignNodeV1(
                    id = "orphan",
                    componentId = "m3/text",
                    properties = mapOf("text" to StringValueV1("drawn by nobody")),
                  )) +
                ("placed" to
                  placed.nodes
                    .getValue("placed")
                    .copy(slots = mapOf("content" to listOf("orphan")))),
            components = placed.components,
          )

        val issue = catalogs.validate(withChild, catalog)
        assertEquals("INVALID_PLACEMENT", issue?.code)
        assertEquals("placed", issue?.nodeId)
        assertEquals("content", issue?.field)
      }

      /**
       * A body root that is itself a placement is an ordinary composition, resolved through nested
       * placements.
       */
      test("a component whose body places another component still resolves in a slot") {
        val catalogs = fixtureCatalogExecutor()
        val catalog = catalogs.listCatalogs().single()
        val nested =
          productionRuntimeDocument().withPlacement().let { base ->
            base.copy(
              nodes =
                base.nodes +
                  ("surface" to
                    base.nodes
                      .getValue("surface")
                      .copy(slots = mapOf("content" to listOf("text", "outer")))) +
                  ("outer" to
                    DesignNodeV1(
                      id = "outer",
                      componentId = DESIGN_COMPONENT_INSTANCE_COMPONENT_ID,
                      component = DesignComponentInstanceV1("wrapper"),
                    )),
              components =
                base.components +
                  ("wrapper" to DesignComponentV1(name = "Wrapper", root = "placed")),
            )
          }

        assertNull(catalogs.validate(nested, catalog))

        // A declaration whose body root places itself is a cycle; the walk has to stop rather than
        // recurse until the stack gives out. The export gate reports it as `GRAPH_CYCLE`; from here
        // it
        // is simply a body that cannot be resolved.
        val cyclic =
          nested.copy(
            components = nested.components + ("wrapper" to DesignComponentV1("Wrapper", "outer")),
          )
        assertEquals("UNKNOWN_COMPONENT", catalogs.validate(cyclic, catalog)?.code)
      }

      test("a write is refused for the value kind its name states, and only on the write") {
        val catalogs = fixtureCatalogExecutor()
        val catalog = catalogs.listCatalogs().single()
        val text = productionRuntimeDocument().nodes.getValue("text")
        fun coloured(value: UiValueV1) =
          text.copy(properties = text.properties + ("color" to value))

        // #476: a colour written as `string` committed, rendered, and was refused at export with a
        // sentence about `Text`. Refused here instead, naming the node, the field and the wrapper.
        val asString =
          assertNotNull(
            catalogs.validateWrite(catalog, coloured(StringValueV1("#5F6368")), "color"),
          )
        assertEquals("INVALID_PROPERTY", asString.code)
        assertEquals("text", asString.nodeId)
        assertEquals("color", asString.field)
        assertTrue(asString.message.contains("`color` or `colorToken`"), asString.message)
        assertTrue(asString.message.contains("`string`"), asString.message)
        assertNull(catalogs.validateWrite(catalog, coloured(ColorValueV1("#5F6368")), "color"))
        assertNull(catalogs.validateWrite(catalog, coloured(ColorTokenValueV1("primary")), "color"))
        // A role the export can write but the canvas does not draw used to throw inside the
        // renderer.
        val unknownRole =
          assertNotNull(
            catalogs.validateWrite(
              catalog,
              coloured(ColorTokenValueV1("primaryContainer")),
              "color",
            ),
          )
        assertEquals("color", unknownRole.field)
        assertTrue(unknownRole.message.contains("`primaryContainer`"), unknownRole.message)
        // An empty colour is the component's own default, which `startAccentColor` documents.
        assertNull(catalogs.validateWrite(catalog, coloured(ColorValueV1("")), "color"))
        // Bound to state, or not a colour property at all: nothing to say here — `validate`
        // answers.
        assertNull(catalogs.validateWrite(catalog, coloured(StateValueV1("accent")), "color"))
        assertNull(catalogs.validateWrite(catalog, text, "text"))

        // The rule bites on the write and nowhere else: a document that already holds the old
        // spelling still validates as a whole, so an unrelated edit to it is not refused.
        val legacy =
          productionRuntimeDocument()
            .copy(
              nodes =
                productionRuntimeDocument().nodes + ("text" to coloured(StringValueV1("#5F6368"))),
            )
        assertNull(catalogs.validate(legacy, catalog))
      }

      test("a container image key is refused unless the registry lists it, as an asset key is") {
        val catalogs = PublishedCatalogFixtures.executor(linkedSetOf("remote-m3"))
        val catalog = catalogs.listCatalogs().single()
        fun card(key: UiValueV1) =
          DesignNodeV1(
            id = "card",
            componentId = "remote-m3/remote-card",
            properties = mapOf("containerImageKey" to key),
          )

        val unresolved =
          assertNotNull(
            catalogs.validateWrite(
              catalog,
              card(StringValueV1("avatar-lain")),
              "containerImageKey",
            ),
          )
        assertEquals("INVALID_PROPERTY", unresolved.code)
        assertEquals("containerImageKey", unresolved.field)
        assertNull(
          catalogs.validateWrite(
            catalog,
            card(AssetKeyValueV1("jetcaster.cover.google-developers-podcast")),
            "containerImageKey",
          ),
        )
      }

      test("an asset key is refused unless the catalog's registry lists it") {
        val catalogs = fixtureCatalogExecutor(catalogSystemIds = setOf("m3-catalog"))
        val catalog = catalogs.listCatalogs().single()
        fun image(key: UiValueV1) =
          DesignNodeV1(
            id = "photo",
            componentId = "asset/image",
            properties = mapOf("assetKey" to key),
          )

        // #484: the one property whose value the renderer must resolve was the one nothing checked.
        val unresolved =
          assertNotNull(
            catalogs.validateWrite(catalog, image(StringValueV1("avatar-lain")), "assetKey"),
          )
        assertEquals("INVALID_PROPERTY", unresolved.code)
        assertEquals("photo", unresolved.nodeId)
        assertEquals("assetKey", unresolved.field)
        assertTrue(unresolved.message.contains("`avatar-lain`"), unresolved.message)
        assertTrue(
          unresolved.message.contains("jetcaster.cover.android-developers-backstage"),
          "the refusal says what a valid key looks like: ${unresolved.message}",
        )
        assertNull(
          catalogs.validateWrite(
            catalog,
            image(AssetKeyValueV1("jetcaster.cover.google-developers-podcast")),
            "assetKey",
          ),
        )
        // The editor's own insert placeholder is a key the canvas draws, so an insert from the
        // palette
        // is not refused by the rule that refuses an agent's guess.
        assertNull(
          catalogs.validateWrite(catalog, image(StringValueV1("editor.placeholder")), "assetKey"),
        )

        // The registry is also available to the catalog-owned Wear definition.
        val everyCatalog =
          PublishedCatalogFixtures.executor(linkedSetOf("m3-catalog", "wear-m3")).listCatalogs()
        everyCatalog.forEach { each ->
          assertEquals(
            setOf(
              "jetcaster.cover.android-developers-backstage",
              "jetcaster.cover.google-developers-podcast",
              "ui-builder.gate0.cover",
              "editor.placeholder",
            ),
            CurrentM3UiBuilderCatalogExecutor.declaredAssetKeys(each),
            each.benchmark.catalogSystemId,
          )
          // The published Wear policy chooses its own supported colour roles.
          val roles = assertNotNull(CurrentM3UiBuilderCatalogExecutor.declaredColorTokens(each))
          assertTrue(roles.isNotEmpty(), each.benchmark.catalogSystemId)
          assertTrue(
            CurrentM3UiBuilderCatalogExecutor.CANVAS_COLOR_TOKENS.containsAll(roles),
            each.benchmark.catalogSystemId,
          )
        }
        // A catalog that declares no registry says nothing about keys.
        val silent =
          catalog
            .newBuilder()
            .also { it.statusSemantics = kotlinx.serialization.json.JsonObject(emptyMap()) }
            .build()
        assertNull(catalogs.validateWrite(silent, image(StringValueV1("avatar-lain")), "assetKey"))
      }

      test("only explicitly enabled catalogs get independent exact pins") {
        val catalogs = PublishedCatalogFixtures.executor(linkedSetOf("m3-catalog", "remote-m3"))

        assertEquals(
          listOf("m3-catalog", "remote-m3"),
          catalogs.listCatalogs().map { it.benchmark.catalogSystemId },
        )
        val remoteDocument =
          productionRuntimeDocument()
            .copy(
              catalogPin =
                productionRuntimeDocument()
                  .catalogPin
                  .copy(
                    systemId = "remote-m3",
                    catalogRevision = "wear-widget-scaffolds-v1",
                  ),
              roots = listOf("widget"),
              nodes =
                mapOf(
                  "widget" to
                    DesignNodeV1(
                      id = "widget",
                      componentId = "remote-m3/widget-container-small",
                      slots = mapOf("content" to emptyList()),
                    ),
                ),
            )
        val remoteCatalog = assertNotNull(catalogs.resolve(remoteDocument.catalogPin))
        assertNull(catalogs.validate(remoteDocument, remoteCatalog))
        assertTrue(
          remoteCatalog.components.any { it.componentId == "remote-m3/widget-container-small" },
        )
        assertTrue(remoteCatalog.components.none { it.componentId == "m3/button" })
        assertEquals(
          "UNKNOWN_COMPONENT",
          catalogs
            .validate(
              productionRuntimeDocument()
                .copy(
                  catalogPin = remoteDocument.catalogPin,
                  nodes =
                    productionRuntimeDocument().nodes +
                      ("text" to
                        productionRuntimeDocument()
                          .nodes
                          .getValue("text")
                          .copy(componentId = "m3/button")),
                ),
              remoteCatalog,
            )
            ?.code,
        )
        assertNull(
          catalogs.resolve(
            productionRuntimeDocument().catalogPin.copy(systemId = "wear-m3-catalog"),
          ),
        )
        assertFailsWith<IllegalArgumentException> {
          fixtureCatalogExecutor(catalogSystemIds = setOf("remote/m3"))
        }
        assertFailsWith<IllegalArgumentException> {
          fixtureCatalogExecutor(catalogSystemIds = setOf("wear-m3-catalog"))
        }
      }

      test("runtime owns one deterministic packaged renderer bundle") {
        val first = PackagedUiBuilderRenderBundle.copyTo(stateDirectory.resolve("bundle"))
        val repeated = PackagedUiBuilderRenderBundle.copyTo(stateDirectory.resolve("bundle"))

        assertEquals(first, repeated)
        assertTrue(Files.size(first) > 0)
        assertTrue(first.startsWith(stateDirectory.resolve("bundle")))
        // The identity a host keys stored renders by is stable, and is more than the staged bundle:
        // it also covers the projection, which #480 fixed without the bundle having to change.
        val identity = PackagedUiBuilderRenderBundle.digest()
        assertEquals(identity, PackagedUiBuilderRenderBundle.digest())
        assertTrue(identity.matches(Regex("[0-9a-f]{64}")), identity)
        assertNotEquals(first.parent.fileName.toString(), identity)
      }

      test("an export request is revision pinned and changes with saved content") {
        // Which Kotlin a document becomes is `ScreenGenerator`'s answer (off this module's
        // classpath).
        // This module owns the request: a saved revision always produces the same pinned export,
        // and an
        // edit changes it, asserted against an echoing executor.
        val catalog = fixtureCatalogExecutor().listCatalogs().single()
        val exporter = EchoingComposeExportExecutor()
        val first = exporter.export(pinned(productionRuntimeDocument(), catalog))
        val repeated = exporter.export(pinned(productionRuntimeDocument(), catalog))
        val editedDocument =
          productionRuntimeDocument()
            .copy(
              nodes =
                productionRuntimeDocument().nodes +
                  ("text" to
                    productionRuntimeDocument()
                      .nodes
                      .getValue("text")
                      .copy(
                        properties = mapOf("text" to StringValueV1("Changed on revision one")),
                      )),
              revision = 1,
            )
        val edited = exporter.export(pinned(editedDocument, catalog))

        assertEquals(first, repeated)
        assertEquals(sha256(first.content), first.contentDigest)
        assertTrue(
          first.content.contains(
            pinned(productionRuntimeDocument(), catalog).documentHash,
          ),
        )
        assertNotEquals(first.contentDigest, edited.contentDigest)
        assertTrue(edited.content.contains("Changed on revision one"))
        assertFailsWith<IllegalArgumentException> {
          exporter.export(
            pinned(productionRuntimeDocument(), catalog).copy(format = ExportFormatV1.SVG),
          )
        }
      }

      test("unsupported svg and png fail before the exporter and survive service restart") {
        val catalogs = fixtureCatalogExecutor()
        var exports = 0
        fun service() =
          PersistentUiBuilderService(
            storage = FileUiBuilderStateStorage(stateDirectory),
            catalogs = catalogs,
            exporter =
              UiBuilderExportExecutor {
                exports++
                EchoingComposeExportExecutor().export(it)
              },
          )

        val owner = AuthenticatedUiBuilderActor("owner")
        assertIs<UiBuilderServiceResponse.Snapshot>(
          executeProduction(
            service(),
            owner,
            UiBuilderServiceRequest.CreateDesign(productionRuntimeDocument()),
          ),
        )
        val restarted = service()
        assertIs<UiBuilderServiceResponse.Snapshot>(
          executeProduction(
            restarted,
            owner,
            UiBuilderServiceRequest.OpenDesign("production-design"),
          ),
        )
        listOf(ExportFormatV1.SVG, ExportFormatV1.PNG).forEach { format ->
          val error =
            assertIs<UiBuilderServiceResponse.Error>(
                executeProduction(
                  restarted,
                  owner,
                  UiBuilderServiceRequest.ExportDesign("production-design", revision = 0, format),
                ),
              )
              .error
          assertEquals(ServiceErrorCodeV1.BAD_REQUEST, error.code)
        }
        assertEquals(0, exports, "unsupported formats must never reach the artifact executor")
        val compose =
          assertIs<UiBuilderServiceResponse.Export>(
            executeProduction(
              restarted,
              owner,
              UiBuilderServiceRequest.ExportDesign(
                "production-design",
                revision = 0,
                ExportFormatV1.COMPOSE,
              ),
            ),
          )
        assertEquals(1, exports)
        assertTrue(compose.artifact.content.contains("Hello from the saved design"))
      }

      test("protocol projection preserves 99 node renderer fields and rejects revision overflow") {
        val base = productionRuntimeDocument()
        val nodes =
          (1..99).associate { index ->
            "text-$index" to
              DesignNodeV1(
                id = "text-$index",
                componentId = "m3/text",
                properties = mapOf("text" to StringValueV1("Node $index")),
              )
          }
        val large = base.copy(revision = 99, roots = nodes.keys.toList(), nodes = nodes)

        val projected =
          kotlinx.serialization.json.Json.parseToJsonElement(projectRendererDocument(large))
            .jsonObject

        assertEquals(99, projected.getValue("revision").jsonPrimitive.content.toInt())
        assertEquals(99, projected.getValue("nodes").jsonObject.size)
        assertEquals(
          nodes.keys.toList(),
          projected.getValue("roots").jsonArray.map { it.jsonPrimitive.content },
        )
        assertTrue("assets" !in projected)
        assertFailsWith<IllegalArgumentException> {
          projectRendererDocument(base.copy(revision = Int.MAX_VALUE.toLong() + 1))
        }
      }

      test("renderer projection preserves component definitions placements and arguments") {
        val source =
          productionRuntimeDocument()
            .copy(
              roots = listOf("first", "second"),
              components = mapOf("email" to DesignComponentV1("EmailSummary", "body")),
              nodes =
                mapOf(
                  "body" to
                    DesignNodeV1(
                      "body",
                      "m3/text",
                      properties = mapOf("text" to BindingValueV1("subject")),
                    ),
                  "first" to
                    DesignNodeV1(
                      "first",
                      DESIGN_COMPONENT_INSTANCE_COMPONENT_ID,
                      component =
                        DesignComponentInstanceV1(
                          "email",
                          mapOf("subject" to StringValueV1("First")),
                        ),
                    ),
                  "second" to
                    DesignNodeV1(
                      "second",
                      DESIGN_COMPONENT_INSTANCE_COMPONENT_ID,
                      component =
                        DesignComponentInstanceV1(
                          "email",
                          mapOf("subject" to StringValueV1("Second")),
                        ),
                    ),
                ),
            )
        val renderer =
          kotlinx.serialization.json
            .Json { ignoreUnknownKeys = true }
            .decodeFromString<ee.schimke.composeai.uibuilder.export.UiBuilderDocument>(
              projectRendererDocument(source),
            )
        assertEquals(
          "body",
          renderer.components.getValue("email").jsonObject.getValue("root").jsonPrimitive.content,
        )
        for ((id, subject) in listOf("first" to "First", "second" to "Second")) {
          val placement = assertNotNull(renderer.nodes.getValue(id).component)
          assertEquals("email", placement.getValue("componentKey").jsonPrimitive.content)
          assertEquals(
            subject,
            placement
              .getValue("arguments")
              .jsonObject
              .getValue("subject")
              .jsonObject
              .getValue("value")
              .jsonPrimitive
              .content,
          )
        }
        assertEquals(
          "binding",
          renderer.nodes
            .getValue("body")
            .properties
            .getValue("text")
            .jsonObject
            .getValue("type")
            .jsonPrimitive
            .content,
        )
      }

      test("render port receives exact saved document and returns deterministic png and svg") {
        val requests = mutableListOf<UiBuilderRenderRequest>()
        val renderer =
          object : UiBuilderRenderPort {
            override val supportsSvg = true

            override fun renderPng(request: UiBuilderRenderRequest): ByteArray {
              requests += request
              return "png:${request.encodedDocument}".toByteArray()
            }

            override fun renderSvg(request: UiBuilderRenderRequest): ByteArray {
              requests += request
              return "<svg>${request.encodedDocument}</svg>".toByteArray()
            }

            override fun close() = Unit
          }
        ProductionUiBuilderExportExecutor(renderer, EchoingComposeExportExecutor()).use { exporter
          ->
          val catalog =
            fixtureCatalogExecutor(exportCapabilities = exporter.capabilities)
              .listCatalogs()
              .single()
          val initial = pinned(productionRuntimeDocument(), catalog)
          val editedDocument =
            productionRuntimeDocument()
              .copy(
                revision = 1,
                nodes =
                  productionRuntimeDocument().nodes +
                    ("text" to
                      productionRuntimeDocument()
                        .nodes
                        .getValue("text")
                        .copy(
                          properties = mapOf("text" to StringValueV1("Exact edited document")),
                        )),
              )
          val edited = pinned(editedDocument, catalog)

          val png = exporter.export(initial.copy(format = ExportFormatV1.PNG))
          val pngAgain = exporter.export(initial.copy(format = ExportFormatV1.PNG))
          val editedPng = exporter.export(edited.copy(format = ExportFormatV1.PNG))
          val svg = exporter.export(initial.copy(format = ExportFormatV1.SVG))
          val svgAgain = exporter.export(initial.copy(format = ExportFormatV1.SVG))
          val editedSvg = exporter.export(edited.copy(format = ExportFormatV1.SVG))

          assertEquals(png, pngAgain)
          assertEquals(svg, svgAgain)
          assertNotEquals(png.contentDigest, editedPng.contentDigest)
          assertNotEquals(svg.contentDigest, editedSvg.contentDigest)
          assertTrue(
            Base64.getDecoder()
              .decode(editedPng.content)
              .decodeToString()
              .contains("Exact edited document"),
          )
          assertTrue(editedSvg.content.contains("Exact edited document"))
          assertEquals(6, requests.size)
          assertEquals(400, requests.last().widthPx)
          assertEquals(800, requests.last().heightPx)
          assertEquals(1f, requests.last().density)
          assertTrue(requests.last().encodedDocument.contains("Exact edited document"))
        }
      }

      test("a picture refuses placeholders unless its request opts into them") {
        val requests = mutableListOf<UiBuilderRenderRequest>()
        val renderer =
          object : UiBuilderRenderPort {
            override val supportsSvg = true

            override fun renderPng(request: UiBuilderRenderRequest): ByteArray {
              requests += request
              return "png".toByteArray()
            }

            override fun renderSvg(request: UiBuilderRenderRequest): ByteArray {
              requests += request
              return "<svg/>".toByteArray()
            }

            override fun close() = Unit
          }
        ProductionUiBuilderExportExecutor(renderer, EchoingComposeExportExecutor()).use { exporter
          ->
          val catalog =
            fixtureCatalogExecutor(exportCapabilities = exporter.capabilities)
              .listCatalogs()
              .single()
          val strict = pinned(productionRuntimeDocument(), catalog)
          // Whatever the catalog says of its components: the renderer decides what it can draw.
          exporter.export(strict.copy(format = ExportFormatV1.PNG))
          exporter.export(strict.copy(format = ExportFormatV1.SVG))
          exporter.export(strict.copy(format = ExportFormatV1.PNG, allowPlaceholders = true))
          exporter.export(strict.copy(format = ExportFormatV1.SVG, allowPlaceholders = true))
          assertEquals(listOf(false, false, true, true), requests.map { it.allowPlaceholders })
        }
        assertEquals(
          "uiBuilder.placeholders.v1",
          PackagedUiBuilderRenderBundle.PLACEHOLDERS_OVERRIDE_KEY,
        )
        assertEquals("allow", PackagedUiBuilderRenderBundle.PLACEHOLDERS_ALLOW)
      }
    }
}

/** The two-node m3 design every test here starts from; shared with the pack tests. */
internal fun productionRuntimeDocument(): DesignDocumentV1 = productionDocument()

private fun pinned(
  document: DesignDocumentV1,
  catalog: CatalogCapabilityV1,
): RevisionPinnedUiBuilderExport =
  RevisionPinnedUiBuilderExport(
    actor = AuthenticatedUiBuilderActor("owner"),
    designId = document.id,
    revision = document.revision,
    documentHash = sha256(PersistentUiBuilderServiceJsonForTest.encode(document)),
    document = document,
    catalog = catalog,
    format = ExportFormatV1.COMPOSE,
  )

/** The fixture with a `greeting` component over the `text` node, and one placement of it. */
private fun DesignDocumentV1.withPlacement(): DesignDocumentV1 =
  copy(
    nodes =
      nodes +
        ("surface" to
          nodes.getValue("surface").copy(slots = mapOf("content" to listOf("text", "placed")))) +
        ("placed" to
          DesignNodeV1(
            id = "placed",
            componentId = DESIGN_COMPONENT_INSTANCE_COMPONENT_ID,
            component = DesignComponentInstanceV1("greeting"),
          )),
    components = mapOf("greeting" to DesignComponentV1(name = "Greeting", root = "text")),
  )

private fun productionDocument(): DesignDocumentV1 =
  DesignDocumentV1(
    schema = "compose-ui-builder-document/v1-candidate",
    id = "production-design",
    title = "Production design",
    revision = 0,
    catalogPin =
      CatalogReferenceV1(
        systemId = "m3-catalog",
        catalogRevision = "candidate",
        capabilityDigest = CurrentM3UiBuilderCatalogExecutor.CURRENT_CAPABILITY_DIGEST,
        nativeRuntimeId = "candidate",
      ),
    environment =
      DesignEnvironmentV1(
        widthDp = 400,
        heightDp = 800,
        density = 1.0,
        theme = ThemeV1.DARK,
        locale = "en-US",
        fontScale = 1.0,
        layoutDirection = LayoutDirectionV1.LTR,
        windowPosture = WindowPostureV1.FLAT,
        animations = AnimationStateV1.SETTLED,
        networkAccess = false,
      ),
    roots = listOf("surface"),
    nodes =
      linkedMapOf(
        "surface" to
          DesignNodeV1(
            id = "surface",
            componentId = "m3/surface",
            slots = mapOf("content" to listOf("text")),
          ),
        "text" to
          DesignNodeV1(
            id = "text",
            componentId = "m3/text",
            properties = mapOf("text" to StringValueV1("Hello from the saved design")),
          ),
      ),
  )

private object PersistentUiBuilderServiceJsonForTest {
  private val json = kotlinx.serialization.json.Json { encodeDefaults = true }

  fun encode(document: DesignDocumentV1): String =
    json.encodeToString(DesignDocumentV1.serializer(), document)
}

private fun executeProduction(
  service: PersistentUiBuilderService,
  actor: AuthenticatedUiBuilderActor,
  request: UiBuilderServiceRequest,
): UiBuilderServiceResponse {
  var completion: Result<UiBuilderServiceResponse>? = null
  suspend { service.execute(UiBuilderServiceCall(actor, request)) }
    .startCoroutine(
      object : Continuation<UiBuilderServiceResponse> {
        override val context = EmptyCoroutineContext

        override fun resumeWith(result: Result<UiBuilderServiceResponse>) {
          completion = result
        }
      },
    )
  return completion?.getOrThrow() ?: error("synchronous service call suspended")
}

/**
 * A Compose executor that echoes its request, for tests about pinning rather than source. Not a
 * generator: `checkUiBuilderRuntimeBoundary` keeps `preview-discovery` off this module.
 */
private class EchoingComposeExportExecutor : UiBuilderExportExecutor {
  override fun export(request: RevisionPinnedUiBuilderExport): ExportArtifactV1 {
    require(request.format == ExportFormatV1.COMPOSE) {
      "${request.format} export is unsupported by this executor"
    }
    require(request.revision == request.document.revision) { "export revision/document mismatch" }
    require(request.document.id == request.designId) { "export design/document mismatch" }
    val content =
      "// pinned ${request.designId}@${request.revision} ${request.documentHash}\n" +
        PersistentUiBuilderServiceJsonForTest.encode(request.document)
    return ExportArtifactV1(
      format = ExportFormatV1.COMPOSE,
      mediaType = "text/x-kotlin; charset=utf-8",
      encoding = ExportEncodingV1.UTF8,
      content = content,
      contentDigest = sha256(content),
    )
  }
}

private fun sha256(value: String): String =
  MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") {
    "%02x".format(it)
  }
