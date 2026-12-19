package ee.schimke.composeai.uibuilder.export

import ee.schimke.watchface.wff.WffAttribute
import ee.schimke.watchface.wff.WffElement
import ee.schimke.watchface.wff.WffNode
import ee.schimke.watchface.wff.WffXmlParser
import ee.schimke.watchface.wff.WffXmlWriter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * The XML projection interpreter on its own, against a toy catalog that is no real format: a
 * `toy/dial` drawing a `<Dial><Ring/></Dial>`, a `toy/needle` placed inside the ring, a
 * `toy/picture` replacing the dial's `<Face>`, a `glyphs` override and a `sweep` preset.
 */
class XmlProjectionTest {
  private val statusSemantics =
    Json.parseToJsonElement(
      """
      {
        "builtins": {
          "toy/dial": {
            "traits": ["Dial"],
            "slots": {"content": {"acceptedTraits": ["Needle", "Picture"]}},
            "properties": [
              {"name": "start", "jsonType": "number"},
              {"name": "end", "jsonType": "number"},
              {"name": "glyphs", "jsonType": "string"},
              {"name": "bend", "jsonType": "string"},
              {"name": "radius", "jsonType": "number"},
              {"name": "face", "jsonType": "string"}
            ]
          },
          "toy/needle": {
            "traits": ["Needle"],
            "properties": [
              {"name": "drives", "jsonType": "string", "allowedValues": ["ring", "dial"]},
              {"name": "value", "jsonType": "string"},
              {"name": "sweep", "jsonType": "string", "allowedValues": ["half", "quarter", "own"]}
            ]
          },
          "toy/picture": {
            "traits": ["Picture"],
            "properties": [{"name": "src", "jsonType": "string"}, {"name": "font", "jsonType": "string"}]
          },
          "toy/label": {"traits": ["Label"], "properties": []}
        },
        "xmlProjection": {
          "version": 1,
          "builtins": {
            "toy/needle": {
              "element": {
                "tag": "Needle",
                "attributes": [
                  {"property": "drives", "attribute": "target"},
                  {"property": "value", "required": true}
                ]
              },
              "placement": [
                {"when": {"property": "drives", "in": ["ring"]}, "into": "Ring",
                 "refuse": "a needle driving the ring needs one; `{parent}` has none"}
              ],
              "presets": {
                "sweep": {
                  "passThrough": ["own"],
                  "let": {"from": "parent.start ?? 0", "to": "parent.end ?? 360", "span": "(to - from) * 2"},
                  "set": {"drives": "ring", "value": "{from} {span:signed} * {share}"},
                  "values": {"half": {"share": "0.5"}, "quarter": {"share": "0.25"}},
                  "unresolved": "sweep `{value}` needs numeric angles"
                }
              }
            },
            "toy/picture": {
              "element": {"tag": "Picture", "attributes": [{"property": "src", "required": true}]},
              "replaces": {"element": "Face", "provides": [{"property": "face", "attribute": "name"}],
                           "refuseIfSet": "face `{face}` and a `{child}` both draw the face"},
              "assets": {"src": "image", "font": "font"},
              "after": ["Ring"]
            },
            "toy/dial": {
              "overrides": [
                {"when": {"property": "glyphs"}, "element": "Ring", "renameTo": "GlyphRing",
                 "attributes": {"set": "{glyphs}"}},
                {"when": {"property": "bend"}, "element": "Ring", "renameTo": "BentRing",
                 "let": {"r": "radius ?? (element.size / 2)"},
                 "attributes": {"radius": "{r}", "angle": "{bend}"},
                 "drop": ["tick"], "owned": true}
              ]
            }
          }
        }
      }
      """,
    ) as JsonObject

  private val projection = XmlProjection.from(statusSemantics)!!

  private fun values(vararg pairs: Pair<String, String>) =
    object : XmlProjection.Values {
      val map = pairs.toMap()

      override fun string(name: String) = map[name]

      override fun number(name: String) = map[name]
    }

  private fun xml(text: String) = WffXmlParser.parse(text).root

  /** What the toy dial writes in code: `<Dial><Face name/><Ring/></Dial>` and its children. */
  private fun dial(face: String, children: List<WffNode>) =
    WffElement(
      "Dial",
      emptyList(),
      listOf(
        WffElement("Face", listOf(WffAttribute("name", face)), emptyList()),
        WffElement("Ring", emptyList(), emptyList()),
      ) + children,
    )

  @Test
  fun `the catalog's own declarations are read`() {
    assertEquals(setOf("ring", "dial"), projection.properties("toy/needle")!!["drives"]!!.allowed)
    assertTrue(projection.accepts("toy/dial", "content", "toy/needle"))
    assertTrue(!projection.accepts("toy/dial", "content", "toy/label"))
    assertEquals(setOf("toy/needle", "toy/picture"), projection.acceptedIn("toy/dial", "content"))
    assertEquals("toy/needle", projection.componentForTag("Needle"))
    assertNull(XmlProjection.from(JsonObject(emptyMap())))
  }

  @Test
  fun `an element is written from its declared attributes and refused without a required one`() {
    val written =
      projection.write("toy/needle", values("drives" to "dial", "value" to "3"), emptyList()) {
        error(it)
      }
    assertEquals("""<Needle target="dial" value="3"/>""", WffXmlWriter.write(written!!).trim())
    var why = ""
    assertNull(projection.write("toy/needle", values("drives" to "dial"), emptyList()) { why = it })
    assertEquals("value: <Needle> requires it", why)
  }

  @Test
  fun `a placement moves a child into the parent's element, or refuses with the declared reason`() {
    val needle = xml("""<Needle target="ring" value="1"/>""")
    val child = XmlProjection.Child("toy/needle", values("drives" to "ring"), needle)
    val placed =
      projection.arrange("toy/dial", values(), dial("f", listOf(needle)), listOf(child), false) {
        _,
        it ->
        error(it)
      }
    assertEquals(
      """<Dial><Face name="f"/><Ring><Needle target="ring" value="1"/></Ring></Dial>""",
      WffXmlWriter.write(placed).replace(Regex(">\\s+<"), "><").trim(),
    )
    // A needle driving the dial itself stays where it is.
    val stays = XmlProjection.Child("toy/needle", values("drives" to "dial"), needle)
    assertEquals(
      dial("f", listOf(needle)),
      projection.arrange("toy/dial", values(), dial("f", listOf(needle)), listOf(stays), false) {
        _,
        _ ->
      },
    )
    // Nowhere to go: refused, or left in place when lenient.
    val bare = WffElement("Bare", emptyList(), listOf(needle))
    var why = ""
    projection.arrange("toy/bare", values(), bare, listOf(child), false) { _, it -> why = it }
    assertEquals("a needle driving the ring needs one; `toy/bare` has none", why)
    assertEquals(
      bare,
      projection.arrange("toy/bare", values(), bare, listOf(child), true) { _, _ -> },
    )
  }

  @Test
  fun `a replacement provides what the parent needs and takes the element's place`() {
    var why = ""
    assertEquals(
      mapOf("face" to XmlProjection.PLACEHOLDER),
      projection.provided(listOf("toy/picture"), values()) { why = it },
    )
    assertNull(projection.provided(listOf("toy/picture"), values("face" to "f")) { why = it })
    assertEquals("face `f` and a `toy/picture` both draw the face", why)

    val picture = xml("""<Picture src="p"/>""")
    val child = XmlProjection.Child("toy/picture", values("src" to "p"), picture)
    val replaced =
      projection.arrange(
        "toy/dial",
        values(),
        dial(XmlProjection.PLACEHOLDER, listOf(picture)),
        listOf(child),
        false,
      ) { _, it ->
        error(it)
      }
    val expected = """<Dial><Picture src="p"/><Ring/></Dial>"""
    assertEquals(expected, WffXmlWriter.write(replaced).replace(Regex(">\\s+<"), "><").trim())
    // The importer puts a placeholder back where it was.
    val inverted = projection.invertReplacement(xml(expected))
    assertEquals(
      listOf("Face", "Picture", "Ring"),
      inverted.children.filterIsInstance<WffElement>().map { it.name },
    )
    assertEquals(XmlProjection.PLACEHOLDER, inverted.childElements.first().attr("name"))
  }

  @Test
  fun `an override renames the parent's own element and is undone on import`() {
    val written =
      projection.arrange(
        "toy/dial",
        values("glyphs" to "big"),
        dial("f", emptyList()),
        emptyList(),
        false,
      ) { _, it ->
        error(it)
      }
    assertEquals(
      listOf("Face", "GlyphRing"),
      written.children.filterIsInstance<WffElement>().map { it.name },
    )
    assertEquals("big", written.childElements.last().attr("set"))
    val (back, found) = projection.invertOverrides("toy/dial", written)
    assertEquals(listOf("Face", "Ring"), back.childElements.map { it.name })
    assertEquals(mapOf("glyphs" to "big"), found)
    // A slot child's own element of that tag is not the parent's.
    val child = WffElement("Ring", emptyList(), emptyList())
    val withChild = WffElement("Dial", emptyList(), listOf(child))
    assertEquals(
      withChild,
      projection.arrange(
        "toy/dial",
        values("glyphs" to "big"),
        withChild,
        listOf(XmlProjection.Child("toy/needle", null, child)),
        false,
      ) { _, _ ->
      },
    )
  }

  @Test
  fun `only a pure fallback let gives its property back on import`() {
    assertEquals("radius", XmlProjection.letSource("radius ?? 50"))
    assertEquals("radius", XmlProjection.letSource("radius ?? (element.width / 2)"))
    assertEquals("radius", XmlProjection.letSource("radius ?? -4"))
    assertEquals("radius", XmlProjection.letSource("radius ?? other ?? 3"))
    // `??` binds tighter than arithmetic: these do not keep the property's own value.
    assertEquals(null, XmlProjection.letSource("radius ?? 50 * 2"))
    assertEquals(null, XmlProjection.letSource("radius ?? 50 + 1"))
    assertEquals(null, XmlProjection.letSource("radius ?? 50 - 1"))
    assertEquals(null, XmlProjection.letSource("2 * radius ?? 50"))
  }

  @Test
  fun `an override's lets default from the written element, drop attributes and read back`() {
    val sized =
      WffElement(
        "Dial",
        listOf(WffAttribute("size", "300")),
        listOf(WffElement("Ring", listOf(WffAttribute("tick", "5")), emptyList())),
      )
    fun bent(vararg pairs: Pair<String, String>) =
      projection
        .arrange("toy/dial", values(*pairs), sized, emptyList(), false) { _, it -> error(it) }
        .childElements
        .single()
    // Unset, the radius is half the dial's own size; set, it is the node's own.
    assertEquals(
      """<BentRing radius="150" angle="30"/>""",
      WffXmlWriter.write(bent("bend" to "30")).trim(),
    )
    assertEquals("90", bent("bend" to "30", "radius" to "90").attr("radius"))
    // A let over a value that is not a number leaves its attribute unset.
    assertEquals(
      """<BentRing angle="30"/>""",
      WffXmlWriter.write(bent("bend" to "30", "radius" to "[X]")).trim(),
    )
    // Renamed back, the `radius ?? …` let gives its property back.
    val written =
      projection.arrange("toy/dial", values("bend" to "30"), sized, emptyList(), false) { _, it ->
        error(it)
      }
    val (back, found) = projection.invertOverrides("toy/dial", written)
    assertEquals("Ring", back.childElements.single().name)
    assertEquals(mapOf("radius" to "150", "bend" to "30"), found)
    // Only the bend writes a radius: without one it does not apply.
    assertEquals(setOf("radius"), projection.inapplicable("toy/dial", values()))
    assertEquals(emptySet(), projection.inapplicable("toy/dial", values("bend" to "30")))
    // Owned: an import that kept them on the <Ring> writes none once the bend is cleared.
    val kept =
      WffElement(
        "Dial",
        emptyList(),
        listOf(
          WffElement(
            "Ring",
            listOf(WffAttribute("radius", "150"), WffAttribute("tick", "5")),
            emptyList(),
          ),
        ),
      )
    assertEquals(
      """<Ring tick="5"/>""",
      WffXmlWriter.write(
          projection
            .arrange("toy/dial", values(), kept, emptyList(), false) { _, it -> error(it) }
            .childElements
            .single(),
        )
        .trim(),
    )
  }

  @Test
  fun `a preset writes its templates from the parent's values, and reads back`() {
    val parent = values("start" to "-30", "end" to "60")
    val result =
      assertIs<XmlProjection.PresetResult.Write>(
        projection.presetValues("toy/needle", values("sweep" to "half"), parent),
      )
    assertEquals(mapOf("drives" to "ring", "value" to "-30 + 180 * 0.5"), result.properties)
    // A negative span subtracts; unset angles take their fallbacks.
    assertEquals(
      mapOf("drives" to "ring", "value" to "90 - 120 * 0.25"),
      (projection.presetValues(
          "toy/needle",
          values("sweep" to "quarter"),
          values("start" to "90", "end" to "30"),
        ) as XmlProjection.PresetResult.Write)
        .properties,
    )
    assertEquals(
      "0 + 720 * 0.5",
      (projection.presetValues("toy/needle", values("sweep" to "half"), null)
          as XmlProjection.PresetResult.Write)
        .properties["value"],
    )
    assertEquals(
      XmlProjection.PresetResult.None,
      projection.presetValues("toy/needle", values("sweep" to "own"), parent),
    )
    // A value that is set but is no number cannot be swept.
    assertEquals(
      XmlProjection.PresetResult.Refused("sweep `half` needs numeric angles"),
      projection.presetValues("toy/needle", values("sweep" to "half"), values("start" to "[X]")),
    )
    assertIs<XmlProjection.PresetResult.Refused>(
      projection.presetValues("toy/needle", values("sweep" to "most"), parent),
    )
    // The importer recognises exactly a preset's output.
    assertEquals(
      Triple("sweep", "half", setOf("drives", "value")),
      projection.matchPreset(
        "toy/needle",
        values("drives" to "ring", "value" to "-30 + 180 * 0.5"),
        parent,
      ),
    )
    assertNull(
      projection.matchPreset("toy/needle", values("drives" to "ring", "value" to "7"), parent),
    )
  }

  @Test
  fun `declared order, and assets of the wrong kind`() {
    val picture = WffElement("Picture", emptyList(), emptyList())
    val ring = WffElement("Ring", emptyList(), emptyList())
    val other = WffElement("Other", emptyList(), emptyList())
    assertEquals(
      listOf(other, ring, picture),
      projection.ordered(listOf(picture, other, ring)) {
        if (it === picture) "toy/picture" else null
      },
    )
    val document =
      watchFaceDesign(
        listOf("p"),
        wffNode("p", "toy/picture", mapOf("src" to "photo", "font" to "photo")),
        assets = Json.parseToJsonElement("""{"photo": {"mediaType": "image/png"}}""") as JsonObject,
      )
    assertEquals(mapOf("photo" to "font"), projection.assetReferences(document))
    assertEquals(
      listOf(
        Triple(
          "p",
          "font",
          "font `photo` names a `image` asset (image/png); it must name a `font` asset",
        ),
      ),
      projection.assetIssues(document),
    )
  }
}
