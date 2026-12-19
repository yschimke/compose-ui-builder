package ee.schimke.composeai.uibuilder.export

import ee.schimke.watchface.wff.WffValidator
import ee.schimke.watchface.wff.WffVersion
import ee.schimke.watchface.wff.WffXmlParser
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The Watch Face Format vocabulary the published catalog declares as data in its
 * `statusSemantics.xmlProjection` (arc sweeps and thickness, the "Fill with" presets, gradients,
 * photos, bitmap fonts, animations and font assets), exported and imported through [XmlProjection]
 * with no code of its own: where each is written, what each requires, the format version each
 * needs, a face the format's own validator accepts, and a lossless round trip.
 */
class WatchFaceProjectionTest {
  private fun import(xml: String, version: Int = 5) =
    assertIs<WatchFaceXmlImporter.Result.Imported>(
      WatchFaceXmlImporter.import(
        xml,
        WatchFaceXmlImporter.Options(wffVersion = version, projection = publishedProjection),
      ),
    )

  private fun export(document: UiBuilderDocument): String = exportedXml(document)

  private fun face(scene: String) =
    "<WatchFace width=\"450\" height=\"450\">\n<Scene>\n$scene\n</Scene>\n</WatchFace>"

  /** Imports [scene] as a face, checks the tree comes back identical, and returns the import. */
  private fun roundTrip(scene: String): WatchFaceXmlImporter.Result.Imported {
    val xml = face(scene)
    val imported = import(xml)
    assertEquals(WffXmlParser.parse(xml), WffXmlParser.parse(export(imported.document)))
    return imported
  }

  private fun WatchFaceXmlImporter.Result.Imported.nodes(component: String) =
    document.nodes.values.filter { it.componentId == component }

  private fun WatchFaceXmlImporter.Result.Imported.raws() = nodes(WatchFaceXmlExporter.RAW).size

  private fun UiBuilderNode.text(name: String): String? =
    ((properties[name] as? JsonObject)?.get("value") as? JsonPrimitive)?.content

  private fun UiBuilderDocument.ofComponent(component: String) =
    nodes.values.filter { it.componentId == component }

  private fun string(value: String) =
    JsonObject(mapOf("type" to JsonPrimitive("string"), "value" to JsonPrimitive(value)))

  private fun UiBuilderDocument.with(node: UiBuilderNode, vararg properties: Pair<String, String>) =
    copy(
      nodes =
        nodes +
          (node.id to
            node.copy(
              properties =
                JsonObject(node.properties + properties.map { (k, v) -> k to string(v) }),
            )),
    )

  private fun UiBuilderDocument.set(
    node: UiBuilderNode,
    name: String,
    type: String,
    value: JsonPrimitive,
  ): UiBuilderDocument =
    copy(
      nodes =
        nodes +
          (node.id to
            nodes
              .getValue(node.id)
              .copy(
                properties =
                  JsonObject(
                    nodes.getValue(node.id).properties +
                      (name to
                        buildJsonObject {
                          put("type", type)
                          put("value", value)
                        }),
                  ),
              )),
    )

  private fun imported(xml: String) = import(xml, version = 2).document

  private fun values(vararg pairs: Pair<String, String>) =
    object : XmlProjection.Values {
      override fun string(name: String) = pairs.toMap()[name]

      override fun number(name: String) = pairs.toMap()[name]
    }

  private fun emitted(document: UiBuilderDocument) =
    assertIs<WatchFaceXmlExporter.Result.Emitted>(WatchFaceXmlExporter.export(document, projected))

  private fun valid(xml: String, version: Int) {
    val errors = WffValidator.errors(WffXmlParser.parse(xml), WffVersion.fromNumber(version)!!)
    assertEquals(emptyList(), errors.map { "${it.path}: ${it.message}" }, xml)
  }

  private fun circle(vararg paint: String) =
    listOf(
      wffNode(
        "part",
        WatchFaceXmlExporter.PART_DRAW,
        mapOf("x" to 0, "y" to 0, "width" to 450, "height" to 450),
        mapOf("content" to listOf("circle")),
      ),
      wffNode(
        "circle",
        WatchFaceXmlExporter.SHAPE,
        mapOf("shape" to "ellipse", "x" to 0, "y" to 0, "width" to 450, "height" to 450),
        mapOf("content" to paint.toList()),
      ),
    )

  @Test
  fun `a gradient is written inside its fill or stroke and needs its colours and stops`() {
    val document =
      watchFaceDesign(
        listOf("part"),
        *circle("fill", "stroke").toTypedArray(),
        wffNode(
          "fill",
          WatchFaceXmlExporter.FILL,
          mapOf("color" to "#ff000000"),
          mapOf("content" to listOf("linear")),
        ),
        wffNode(
          "linear",
          "wff/linear-gradient",
          mapOf(
            "startX" to 0,
            "startY" to 0,
            "endX" to 450,
            "endY" to 450,
            "colors" to "#ff000000 #ff4488ff",
            "positions" to "0 1",
          ),
        ),
        wffNode(
          "stroke",
          WatchFaceXmlExporter.STROKE,
          mapOf("color" to "#ffffffff", "thickness" to 4),
          mapOf("content" to listOf("radial")),
        ),
        wffNode(
          "radial",
          "wff/radial-gradient",
          mapOf(
            "centerX" to 225,
            "centerY" to 225,
            "radius" to 225.5,
            "colors" to "#ffffffff #ff000000",
            "positions" to "0 1",
          ),
          mapOf("content" to listOf("spin")),
        ),
        wffNode(
          "spin",
          WatchFaceXmlExporter.TRANSFORM,
          mapOf("target" to "angle", "rotateWith" to "second-sweep"),
        ),
      )
    val xml = exportedXml(document)
    valid(xml, 2)
    assertTrue(
      "<Fill color=\"#ff000000\">\n          <LinearGradient startX=\"0\" startY=\"0\" " +
        "endX=\"450\" endY=\"450\" colors=\"#ff000000 #ff4488ff\" positions=\"0 1\"/>" in xml,
      xml,
    )
    assertTrue(
      "<RadialGradient centerX=\"225\" centerY=\"225\" radius=\"225.5\" " +
        "colors=\"#ffffffff #ff000000\" positions=\"0 1\">\n" in xml,
      xml,
    )
    val stopless =
      document.copy(
        nodes =
          document.nodes +
            ("linear" to
              document.nodes.getValue("linear").let {
                it.copy(properties = JsonObject(it.properties - "colors" - "positions"))
              }),
      )
    val reason = refusalOf(stopless)
    assertTrue("nodes.linear" in reason && "colors and positions" in reason, reason)
  }

  @Test
  fun `a sweep gradient keeps its direction and angles`() {
    val xml =
      exportedXml(
        watchFaceDesign(
          listOf("part"),
          *circle("fill").toTypedArray(),
          wffNode(
            "fill",
            WatchFaceXmlExporter.FILL,
            mapOf("color" to "#ff000000"),
            mapOf("content" to listOf("sweep")),
          ),
          wffNode(
            "sweep",
            "wff/sweep-gradient",
            mapOf(
              "centerX" to 225,
              "centerY" to 225,
              "startAngle" to 0,
              "endAngle" to 270,
              "direction" to "COUNTER_CLOCKWISE",
              "colors" to "#ff00ff00 #ffff0000",
              "positions" to "0 1",
            ),
          ),
        ),
      )
    valid(xml, 2)
    assertTrue(
      "<SweepGradient centerX=\"225\" centerY=\"225\" startAngle=\"0\" endAngle=\"270\" " +
        "direction=\"COUNTER_CLOCKWISE\" colors=\"#ff00ff00 #ffff0000\" positions=\"0 1\"/>" in xml,
      xml,
    )
  }

  private fun photoFace(version: Int, vararg configuration: Pair<String, Any>) =
    watchFaceDesign(
      listOf("picture"),
      wffNode(
        "configs",
        WatchFaceXmlExporter.USER_CONFIGURATIONS,
        slots = mapOf("content" to listOf("wall")),
      ),
      wffNode(
        "wall",
        "wff/photos-configuration",
        mapOf("id" to "wall", "configType" to "SINGLE") + configuration,
      ),
      wffNode(
        "picture",
        WatchFaceXmlExporter.PART_IMAGE,
        mapOf("x" to 0, "y" to 0, "width" to 450, "height" to 450),
        mapOf("variants" to listOf("photos")),
      ),
      wffNode(
        "photos",
        "wff/photos",
        mapOf(
          "source" to "[CONFIGURATION.wall]",
          "defaultImageResource" to "default_photo",
          "change" to "TAP",
        ),
      ),
      face = listOf("configs"),
      wffVersion = version,
    )

  @Test
  fun `photos draw in place of the image from version 4, and are refused below it`() {
    val xml = exportedXml(photoFace(4))
    valid(xml, 4)
    assertTrue("<PhotosConfiguration id=\"wall\" configType=\"SINGLE\"/>" in xml, xml)
    assertTrue(
      "<PartImage x=\"0\" y=\"0\" width=\"450\" height=\"450\">\n" +
        "      <Photos source=\"[CONFIGURATION.wall]\" defaultImageResource=\"default_photo\" " +
        "change=\"TAP\"/>\n    </PartImage>" in xml,
      xml,
    )
    assertTrue("<Image" !in xml, xml)
    // Below version 4 the format has no photos: refused by the version check, by element.
    val old = refusalOf(photoFace(3))
    assertTrue("<PhotosConfiguration> requires WFF version 4" in old, old)
    assertTrue("<Photos> requires WFF version 4" in old, old)
    // The v5 attributes of the configuration need version 5.
    val named = refusalOf(photoFace(4, "displayName" to "photos_label"))
    assertTrue("'displayName' on <PhotosConfiguration> requires WFF version 5" in named, named)
    valid(exportedXml(photoFace(5, "displayName" to "photos_label")), 5)
    // Both a resource and photos is refused rather than one silently dropped.
    val both =
      photoFace(4).let { document ->
        val picture = document.nodes.getValue("picture")
        document.copy(
          nodes =
            document.nodes +
              ("picture" to
                picture.copy(
                  properties =
                    JsonObject(picture.properties + ("resource" to wffLiteral("resource", "dial"))),
                )),
        )
      }
    assertTrue("draws the wearer's photos" in refusalOf(both), refusalOf(both))
  }

  private fun bitmapFace(fontName: String = "digits") =
    watchFaceDesign(
      listOf("steps", "clock"),
      wffNode(
        "configs",
        WatchFaceXmlExporter.USER_CONFIGURATIONS,
        slots = mapOf("content" to listOf("hr")),
      ),
      wffNode(
        "hr",
        WatchFaceXmlExporter.BOOLEAN_CONFIGURATION,
        mapOf("id" to "hr", "displayName" to "hr_label", "defaultValue" to "TRUE"),
      ),
      wffNode("fonts", "wff/bitmap-fonts", slots = mapOf("content" to listOf("font"))),
      wffNode(
        "font",
        "wff/bitmap-font",
        mapOf("name" to fontName),
        mapOf("content" to listOf("zero", "am")),
      ),
      wffNode(
        "zero",
        "wff/bitmap-character",
        mapOf("name" to "0", "resource" to "digit_0", "width" to 40, "height" to 60),
      ),
      wffNode(
        "am",
        "wff/bitmap-word",
        mapOf(
          "name" to "AM",
          "resource" to "word_am",
          "width" to 50,
          "height" to 30,
          "marginTop" to 2,
        ),
      ),
      wffNode(
        "steps",
        WatchFaceXmlExporter.PART_TEXT,
        mapOf(
          "x" to 0,
          "y" to 300,
          "width" to 450,
          "height" to 60,
          "text" to "%d",
          "parameters" to "[STEP_COUNT]",
          "bitmapFont" to "digits",
          "fontSize" to 60,
        ),
      ),
      wffNode(
        "clock",
        WatchFaceXmlExporter.DIGITAL_CLOCK,
        mapOf("x" to 0, "y" to 150, "width" to 450, "height" to 80),
        mapOf("texts" to listOf("time")),
      ),
      wffNode(
        "time",
        WatchFaceXmlExporter.TIME_TEXT,
        mapOf("bitmapFont" to "digits", "fontSize" to 80, "color" to "#ffffcc00"),
      ),
      // The fonts are listed first: the export still writes them after the configurations.
      face = listOf("fonts", "configs"),
    )

  @Test
  fun `bitmap fonts sit between the configurations and the scene and texts draw with them`() {
    val xml = exportedXml(bitmapFace())
    valid(xml, 2)
    val face = WffXmlParser.parse(xml).root.childElements.map { it.name }
    assertEquals(listOf("UserConfigurations", "Metadata", "BitmapFonts", "Scene"), face)
    assertTrue(
      "<BitmapFont name=\"digits\">\n" +
        "      <Character name=\"0\" resource=\"digit_0\" width=\"40\" height=\"60\"/>\n" +
        "      <Word name=\"AM\" resource=\"word_am\" width=\"50\" height=\"30\" marginTop=\"2\"/>" in
        xml,
      xml,
    )
    // The text's own `<Font>` renamed by the catalog's override, its family the bitmap font.
    assertTrue(
      "<Text>\n        <BitmapFont family=\"digits\" size=\"60\" color=\"#ffffffff\">\n" +
        "          <Template>%d<Parameter expression=\"[STEP_COUNT]\"/></Template>" in xml,
      xml,
    )
    assertTrue("<BitmapFont family=\"digits\" size=\"80\" color=\"#ffffcc00\"/>" in xml, xml)
    assertTrue("<Font" !in xml, xml)
  }

  @Test
  fun `a glyph without its image or size is refused`() {
    val document = bitmapFace()
    val zero = document.nodes.getValue("zero")
    val reason =
      refusalOf(
        document.copy(
          nodes =
            document.nodes +
              ("zero" to
                zero.copy(properties = JsonObject(zero.properties - "resource" - "width"))),
        ),
      )
    assertTrue("nodes.zero" in reason && "resource and width" in reason, reason)
  }

  @Test
  fun `an animation is written inside its transform and needs a duration`() {
    fun face(vararg animation: Pair<String, Any>) =
      watchFaceDesign(
        listOf("g"),
        wffNode(
          "g",
          WatchFaceXmlExporter.GROUP,
          mapOf("name" to "pulse"),
          mapOf("content" to listOf("t")),
        ),
        wffNode(
          "t",
          WatchFaceXmlExporter.TRANSFORM,
          mapOf("target" to "alpha", "value" to "[SECOND] % 2 * 255"),
          mapOf("content" to listOf("a")),
        ),
        wffNode("a", "wff/animation", animation.toMap()),
      )
    val xml = exportedXml(face("duration" to 0.5, "interpolation" to "EASE_IN_OUT", "repeat" to -1))
    valid(xml, 2)
    assertTrue(
      "<Transform target=\"alpha\" value=\"[SECOND] % 2 * 255\">\n" +
        "        <Animation duration=\"0.5\" interpolation=\"EASE_IN_OUT\" repeat=\"-1\"/>\n" +
        "      </Transform>" in xml,
      xml,
    )
    val reason = refusalOf(face("interpolation" to "LINEAR"))
    assertTrue("nodes.a" in reason && "duration" in reason, reason)
  }

  private fun asset(mediaType: String) = buildJsonObject {
    put("mediaType", mediaType)
    put("contentDigest", "sha256:" + "0".repeat(64))
    put("source", buildJsonObject { put("type", "uploaded") })
  }

  @Test
  fun `a font family may name a font asset, which the bundle carries as res font`() {
    fun face(family: String, assets: JsonObject) =
      watchFaceDesign(
        listOf("label", "dial"),
        wffNode(
          "label",
          WatchFaceXmlExporter.PART_TEXT,
          mapOf(
            "text" to "%s",
            "parameters" to "[DAY_OF_WEEK_S]",
            "family" to family,
            "fontSize" to 30,
          ),
        ),
        wffNode("dial", WatchFaceXmlExporter.PART_IMAGE, mapOf("resource" to "dial_face")),
        assets = assets,
      )
    val assets =
      JsonObject(mapOf("my_font" to asset("font/ttf"), "dial_face" to asset("image/png")))
    val document = face("my_font", assets)
    val xml = exportedXml(document)
    valid(xml, 2)
    assertTrue("<Font family=\"my_font\" size=\"30\" color=\"#ffffffff\">" in xml, xml)
    assertNull(WatchFaceDesignValidation.check(document, publishedProjection))
    // What the packager carries, and as what: a font asset goes in `res/font/<name>`.
    assertEquals(
      mapOf("my_font" to "font", "dial_face" to "image"),
      publishedProjection.assetReferences(document),
    )
    // A family with no asset of that name (a system or host-bundled font) is written, not listed.
    val system = face("roboto_flex", assets)
    assertTrue("family=\"roboto_flex\"" in exportedXml(system))
    assertEquals(setOf("dial_face"), publishedProjection.assetReferences(system).keys)
    // A family naming an image upload is a mistake the check and the export name.
    val wrong = face("dial_face", assets)
    val image = assertNotNull(WatchFaceDesignValidation.check(wrong, publishedProjection))
    assertEquals("family", image.field)
    assertTrue("must name a `font` asset" in image.message, image.message)
    assertTrue("must name a `font` asset" in refusalOf(wrong))
  }

  // ---- Arc sweeps and stroke thickness --------------------------------------------------------

  /** A part drawing one inline arc, -150 to 150 degrees, stroked, with [transforms] under it. */
  private fun inlineArc(vararg transforms: UiBuilderNode, shape: String = "arc") =
    watchFaceDesign(
      listOf("ring"),
      wffNode(
        "ring",
        WatchFaceXmlExporter.PART_DRAW,
        mapOf(
          "x" to 0,
          "y" to 0,
          "width" to 450,
          "height" to 450,
          "shape" to shape,
          "centerX" to 225,
          "centerY" to 225,
          "shapeWidth" to 400,
          "shapeHeight" to 400,
          "startAngle" to -150,
          "endAngle" to 150,
          "strokeColor" to "#ff4488ff",
          "strokeWidth" to 12,
        ),
        mapOf("content" to transforms.map { it.id }),
      ),
      *transforms,
    )

  private fun transform(id: String, vararg properties: Pair<String, Any>) =
    wffNode(id, WatchFaceXmlExporter.TRANSFORM, properties.toMap())

  @Test
  fun `each fill-with preset writes its endAngle expression inside the arc`() {
    val fractions =
      mapOf(
        "ranged-value" to
          "([COMPLICATION.RANGED_VALUE_VALUE]-[COMPLICATION.RANGED_VALUE_MIN])/" +
            "([COMPLICATION.RANGED_VALUE_MAX]-[COMPLICATION.RANGED_VALUE_MIN])",
        "goal-progress" to
          "[COMPLICATION.GOAL_PROGRESS_VALUE]/[COMPLICATION.GOAL_PROGRESS_TARGET_VALUE]",
        "battery" to "[BATTERY_PERCENT]/100",
        "steps-goal" to "[STEP_PERCENT]/100",
      )
    // The presets are the catalog's: exactly these values, nothing more.
    assertEquals(
      fractions.keys + "custom",
      publishedProjection.properties("wff/transform")!!.getValue("fillWith").allowed,
    )
    for ((preset, fraction) in fractions) {
      // A preset wins over a value and implies the target.
      val xml = exportedXml(inlineArc(transform("fill", "fillWith" to preset, "value" to "12")))
      val expression = "-150 + 300 * clamp($fraction, 0, 1)"
      val arc = xml.substringAfter("<Arc").substringBefore("</Arc>")
      assertTrue("<Transform target=\"endAngle\" value=\"$expression\"/>" in arc, xml)
      // Inside the arc only: the part itself has no transform.
      assertEquals(1, Regex("<Transform").findAll(xml).count(), xml)
    }
    // A sweep that runs backwards subtracts.
    assertEquals(
      mapOf("target" to "endAngle", "value" to "90 - 180 * clamp([BATTERY_PERCENT]/100, 0, 1)"),
      (publishedProjection.presetValues(
          WatchFaceXmlExporter.TRANSFORM,
          values("fillWith" to "battery"),
          values("startAngle" to "90", "endAngle" to "-90"),
        ) as XmlProjection.PresetResult.Write)
        .properties,
    )
    // Custom writes the transform's own value.
    val custom =
      exportedXml(
        inlineArc(
          transform(
            "fill",
            "fillWith" to "custom",
            "target" to "endAngle",
            "value" to "[SECOND]*6",
          ),
        ),
      )
    assertTrue("<Transform target=\"endAngle\" value=\"[SECOND]*6\"/>" in custom, custom)
  }

  @Test
  fun `arc angle and thickness transforms are written inside the arc and its stroke`() {
    val inline =
      exportedXml(
        inlineArc(
          transform("start", "target" to "startAngle", "value" to "[SECOND]*6"),
          transform("thick", "target" to "thickness", "value" to "[SECOND] % 10"),
          transform("move", "target" to "x", "value" to "1", "mode" to "BY"),
        ),
      )
    val part = WffXmlParser.parse(inline).root.childElements.single { it.name == "Scene" }
    val draw = part.childElements.single()
    val arc = draw.childElements.first { it.name == "Arc" }
    val stroke = arc.childElements.single { it.name == "Stroke" }
    assertEquals(listOf("thickness"), stroke.childElements.map { it.attr("target") })
    assertEquals(
      listOf("startAngle"),
      arc.childElements.filter { it.name == "Transform" }.map { it.attr("target") },
    )
    // A transform of the part's own attribute stays the part's.
    assertEquals(
      listOf("x"),
      draw.childElements.filter { it.name == "Transform" }.map { it.attr("target") },
    )

    // A shape node writes its arc transforms in place, and a stroke node its thickness.
    val shapes =
      watchFaceDesign(
        listOf("part"),
        wffNode(
          "part",
          WatchFaceXmlExporter.PART_DRAW,
          mapOf("x" to 0, "y" to 0, "width" to 450, "height" to 450),
          mapOf("content" to listOf("arc")),
        ),
        wffNode(
          "arc",
          WatchFaceXmlExporter.SHAPE,
          mapOf(
            "shape" to "arc",
            "centerX" to 225,
            "centerY" to 225,
            "width" to 400,
            "height" to 400,
            "startAngle" to 0,
            "endAngle" to 270,
          ),
          mapOf("content" to listOf("stroke", "sweep")),
        ),
        wffNode(
          "stroke",
          WatchFaceXmlExporter.STROKE,
          mapOf("color" to "#ffffffff", "thickness" to 8),
          mapOf("content" to listOf("grow")),
        ),
        transform("grow", "target" to "thickness", "value" to "[SECOND] / 6"),
        transform("sweep", "fillWith" to "steps-goal"),
      )
    val xml = exportedXml(shapes)
    assertTrue(
      "<Stroke color=\"#ffffffff\" thickness=\"8\">\n" in xml &&
        "<Transform target=\"thickness\" value=\"[SECOND] / 6\"/>" in xml,
      xml,
    )
    assertTrue(
      "<Transform target=\"endAngle\" value=\"0 + 270 * clamp([STEP_PERCENT]/100, 0, 1)\"/>\n" +
        "      </Arc>" in xml,
      xml,
    )
  }

  @Test
  fun `an arc transform with no arc to drive is refused by name`() {
    // An ellipse part draws no arc.
    val ellipse =
      refusalOf(
        inlineArc(transform("t", "target" to "endAngle", "value" to "1"), shape = "ellipse"),
      )
    assertTrue("drives an arc" in ellipse && "nodes.t" in ellipse, ellipse)
    assertTrue(
      "drives an arc" in
        refusalOf(inlineArc(transform("t", "fillWith" to "battery"), shape = "rectangle")),
    )
    // A group has no arc either.
    val group =
      watchFaceDesign(
        listOf("g"),
        wffNode("g", WatchFaceXmlExporter.GROUP, emptyMap(), mapOf("content" to listOf("t"))),
        transform("t", "target" to "startAngle", "value" to "1"),
      )
    assertTrue("its parent `wff/group` draws no arc" in refusalOf(group), refusalOf(group))
    // A thickness belongs in a stroke, not in the shape it strokes.
    val unstroked =
      watchFaceDesign(
        listOf("part"),
        wffNode(
          "part",
          WatchFaceXmlExporter.PART_DRAW,
          mapOf("shape" to "ellipse", "fillColor" to "#ff000000"),
          mapOf("content" to listOf("t")),
        ),
        transform("t", "target" to "thickness", "value" to "2"),
      )
    assertTrue("drives a stroke" in refusalOf(unstroked), refusalOf(unstroked))
    // A preset needs the arc's static angles as numbers.
    val expression =
      inlineArc(transform("t", "fillWith" to "battery")).let { document ->
        val ring = document.nodes.getValue("ring")
        document.copy(
          nodes =
            document.nodes +
              ("ring" to
                ring.copy(
                  properties = JsonObject(ring.properties + ("startAngle" to string("[SECOND]*6"))),
                )),
        )
      }
    assertTrue("must be plain numbers" in refusalOf(expression), refusalOf(expression))
    assertTrue(
      "drives the angle" in
        refusalOf(inlineArc(transform("t", "fillWith" to "battery", "rotateWith" to "hour"))),
    )
  }

  @Test
  fun `an arc swept by a preset's expression imports as that preset and round trips`() {
    val xml =
      """
      <WatchFace width="450" height="450" clipShape="CIRCLE">
        <Scene backgroundColor="#ff000000">
          <PartDraw x="0" y="0" width="450" height="450">
            <Arc centerX="225" centerY="225" width="400" height="400" startAngle="-150" endAngle="150">
              <Stroke color="#ff4488ff" thickness="12" cap="ROUND">
                <Transform target="thickness" value="12 + [SECOND] % 2"/>
              </Stroke>
              <Transform target="endAngle" value="-150 + 300 * clamp([BATTERY_PERCENT]/100, 0, 1)"/>
            </Arc>
            <Arc centerX="225" centerY="225" width="300" height="300" startAngle="0" endAngle="360">
              <Stroke color="#ffffffff" thickness="4"/>
              <Transform target="endAngle" value="[SECOND] * 6">
                <Animation duration="0.5" interpolation="EASE_OUT"/>
              </Transform>
            </Arc>
          </PartDraw>
        </Scene>
      </WatchFace>
      """
        .trimIndent()
    val document = imported(xml)
    assertEquals(emptyList(), document.ofComponent(WatchFaceXmlExporter.RAW))
    val transforms = document.ofComponent(WatchFaceXmlExporter.TRANSFORM)
    val battery = transforms.single { it.text("fillWith") != null }
    assertEquals("battery", battery.text("fillWith"))
    assertNull(battery.text("value"))
    assertEquals(
      "[SECOND] * 6",
      transforms
        .single { it.text("target") == "endAngle" && it.text("fillWith") == null }
        .text("value"),
    )
    assertEquals(1, document.ofComponent("wff/animation").size)
    assertEquals(WffXmlParser.parse(xml), WffXmlParser.parse(emitted(document).xml))
    // Another preset is written from the arc it sits in.
    val steps = emitted(document.with(battery, "fillWith" to "steps-goal")).xml
    assertTrue("-150 + 300 * clamp([STEP_PERCENT]/100, 0, 1)" in steps, steps)
    // A preset's value wins over the node's own.
    assertEquals(
      XmlProjection.PresetResult.Write(
        mapOf("target" to "endAngle", "value" to "10 + 80 * clamp([STEP_PERCENT]/100, 0, 1)"),
      ),
      publishedProjection.presetValues(
        WatchFaceXmlExporter.TRANSFORM,
        values("fillWith" to "steps-goal", "value" to "5"),
        values("startAngle" to "10", "endAngle" to "90"),
      ),
    )
  }

  @Test
  fun `gradients in a fill and a stroke are builtins with their transforms`() {
    val imported =
      roundTrip(
        """
        <PartDraw x="0" y="0" width="450" height="450">
          <Ellipse x="0" y="0" width="450" height="450">
            <Fill color="#ff000000">
              <RadialGradient centerX="225" centerY="225" radius="225" colors="#ff202020 #ff000000" positions="0 1"/>
            </Fill>
          </Ellipse>
          <Arc centerX="225" centerY="225" width="420" height="420" startAngle="0" endAngle="360">
            <Stroke color="#ffffffff" thickness="10">
              <SweepGradient centerX="225" centerY="225" startAngle="0" endAngle="360" direction="CLOCKWISE" colors="#ff00ff00 #ffff0000" positions="0 1">
                <Transform target="angle" value="[SECOND]*6"/>
              </SweepGradient>
            </Stroke>
          </Arc>
          <Rectangle x="10" y="10" width="100" height="20">
            <Fill color="#ffffffff"><LinearGradient startX="10" startY="0" endX="110" endY="0" colors="#ff0000ff #ff00ffff #ff00ff00" positions="0 0.5 1"/></Fill>
          </Rectangle>
        </PartDraw>
        """
          .trimIndent(),
      )
    assertEquals(0, imported.raws(), imported.warnings.toString())
    val linear = imported.nodes("wff/linear-gradient").single()
    assertEquals("0 0.5 1", linear.text("positions"))
    assertEquals(1, imported.nodes("wff/radial-gradient").size)
    val sweep = imported.nodes("wff/sweep-gradient").single()
    assertEquals(1, sweep.slots.getValue("content").size)
    val edited =
      export(
        imported.document.set(
          linear,
          "colors",
          "string",
          JsonPrimitive("#ff111111 #ff222222 #ff333333"),
        ),
      )
    assertTrue("""colors="#ff111111 #ff222222 #ff333333"""" in edited, edited)
  }

  @Test
  fun `photos and their configuration are builtins, the part image needing no resource`() {
    val xml =
      """
      <WatchFace width="450" height="450">
        <UserConfigurations>
          <PhotosConfiguration id="wall" configType="MULTIPLE" displayName="photos_label"/>
        </UserConfigurations>
        <Scene>
          <PartImage x="0" y="0" width="450" height="450">
            <Photos source="[CONFIGURATION.wall]" defaultImageResource="default_photo" change="TAP ON_VISIBLE" changeAfterEvery="3"/>
          </PartImage>
        </Scene>
      </WatchFace>
      """
        .trimIndent()
    val imported = import(xml)
    assertEquals(WffXmlParser.parse(xml), WffXmlParser.parse(export(imported.document)))
    assertEquals(0, imported.raws(), imported.warnings.toString())
    val configuration = imported.nodes("wff/photos-configuration").single()
    assertEquals("MULTIPLE", configuration.text("configType"))
    val photos = imported.nodes("wff/photos").single()
    assertEquals("3", photos.text("changeAfterEvery"))
    val edited =
      export(
        imported.document.set(photos, "defaultImageResource", "string", JsonPrimitive("other")),
      )
    assertTrue("""defaultImageResource="other"""" in edited, edited)
  }

  private fun circularText(vararg extra: Pair<String, Any>) =
    watchFaceDesign(
      listOf("rim"),
      wffNode(
        "rim",
        WatchFaceXmlExporter.PART_TEXT,
        mapOf(
          "x" to 0,
          "y" to 0,
          "width" to 450,
          "height" to 450,
          "text" to "%s",
          "parameters" to "[DAY_OF_WEEK_S]",
          "fontSize" to 26,
          "color" to "#ffff9800",
          "align" to "CENTER",
          "circleStartAngle" to 30,
          "circleEndAngle" to 90,
        ) + extra,
      ),
    )

  @Test
  fun `a part-text with a circle is written as a TextCircular round the part's own box`() {
    val xml = exportedXml(circularText())
    valid(xml, 2)
    assertTrue(
      "<TextCircular align=\"CENTER\" centerX=\"225\" centerY=\"225\" width=\"450\" " +
        "height=\"450\" startAngle=\"30\" endAngle=\"90\">\n" +
        "        <Font family=\"SYNC_TO_DEVICE\" size=\"26\" color=\"#ffff9800\">\n" +
        "          <Template>%s<Parameter expression=\"[DAY_OF_WEEK_S]\"/></Template>" in xml,
      xml,
    )
    assertTrue("<Text " !in xml && "<Text>" !in xml, xml)
    // The circle's own centre, box and direction, when set.
    val placed =
      exportedXml(
        circularText(
          "circleCenterX" to 200,
          "circleCenterY" to 210,
          "circleWidth" to 400,
          "circleHeight" to 380,
          "circleDirection" to "COUNTER_CLOCKWISE",
        ),
      )
    valid(placed, 2)
    assertTrue(
      "<TextCircular align=\"CENTER\" centerX=\"200\" centerY=\"210\" width=\"400\" " +
        "height=\"380\" startAngle=\"30\" endAngle=\"90\" direction=\"COUNTER_CLOCKWISE\">" in
        placed,
      placed,
    )
    // With a bitmap font, both overrides apply.
    assertTrue(
      "<BitmapFont family=\"digits\" size=\"26\"" in
        exportedXml(circularText("bitmapFont" to "digits")),
    )
  }

  @Test
  fun `a TextCircular reads back as the part-text with its circle`() {
    val scene =
      """
      <PartText x="0" y="0" width="450" height="450">
        <TextCircular align="CENTER" centerX="225" centerY="225" width="420" height="420" startAngle="30" endAngle="90" direction="CLOCKWISE"><Font family="SYNC_TO_DEVICE" size="26" color="#ffff9800"><Template>%s<Parameter expression="[COMPLICATION.TEXT]"/></Template></Font></TextCircular>
      </PartText>
      """
        .trimIndent()
    val imported = roundTrip(scene)
    assertEquals(0, imported.raws(), imported.warnings.toString())
    val text = imported.nodes(WatchFaceXmlExporter.PART_TEXT).single()
    assertEquals("30", text.text("circleStartAngle"))
    assertEquals("90", text.text("circleEndAngle"))
    assertEquals("225", text.text("circleCenterX"))
    assertEquals("225", text.text("circleCenterY"))
    assertEquals("420", text.text("circleWidth"))
    assertEquals("420", text.text("circleHeight"))
    assertEquals("CLOCKWISE", text.text("circleDirection"))
    assertEquals("CENTER", text.text("align"))
    // Edited, the circle moves.
    val out = export(imported.document.with(text, "circleEndAngle" to "120"))
    assertTrue("endAngle=\"120\"" in out, out)
    valid(out, 5)
    // Cleared, it is a plain <Text> again, with none of the circle's attributes.
    val plain = export(imported.document.with(text, "circleStartAngle" to ""))
    assertTrue("<Text align=\"CENTER\">" in plain, plain)
    valid(plain, 5)
  }

  @Test
  fun `bitmap fonts, their glyphs and the texts that draw with them are builtins`() {
    val xml =
      """
      <WatchFace width="450" height="450">
        <BitmapFonts>
          <BitmapFont name="digits">
            <Character name="0" resource="digit_0" width="40" height="60"/>
            <Character name="1" resource="digit_1" width="30" height="60" marginLeft="2"/>
            <Word name="AM" resource="word_am" width="50" height="30"/>
          </BitmapFont>
        </BitmapFonts>
        <Scene>
          <PartText x="0" y="300" width="450" height="60">
            <Text align="CENTER"><BitmapFont family="digits" size="60"><Template>%d<Parameter expression="[STEP_COUNT]"/></Template></BitmapFont></Text>
          </PartText>
          <DigitalClock x="0" y="150" width="450" height="80">
            <TimeText format="hh:mm" x="0" y="0" width="450" height="80"><BitmapFont family="digits" size="80" color="#ffffcc00"/></TimeText>
          </DigitalClock>
        </Scene>
      </WatchFace>
      """
        .trimIndent()
    val imported = import(xml)
    assertEquals(WffXmlParser.parse(xml), WffXmlParser.parse(export(imported.document)))
    assertEquals(0, imported.raws(), imported.warnings.toString())
    assertEquals(1, imported.nodes("wff/bitmap-fonts").size)
    assertEquals("digits", imported.nodes("wff/bitmap-font").single().text("name"))
    assertEquals(2, imported.nodes("wff/bitmap-character").size)
    assertEquals("AM", imported.nodes("wff/bitmap-word").single().text("name"))
    val text = imported.nodes(WatchFaceXmlExporter.PART_TEXT).single()
    assertEquals("digits", text.text("bitmapFont"))
    assertEquals(
      "digits",
      imported.nodes(WatchFaceXmlExporter.TIME_TEXT).single().text("bitmapFont"),
    )
    // Renaming the font and the text that uses it reaches both.
    val font = imported.nodes("wff/bitmap-font").single()
    val renamed =
      imported.document
        .set(font, "name", "string", JsonPrimitive("big"))
        .set(text, "bitmapFont", "string", JsonPrimitive("big"))
    val out = export(renamed)
    assertTrue("<BitmapFont name=\"big\">" in out, out)
    assertTrue("<BitmapFont family=\"big\" size=\"60\">" in out, out)
    // The time text still names the old font.
    assertTrue("<BitmapFont family=\"digits\" size=\"80\" color=\"#ffffcc00\"/>" in out, out)
  }

  @Test
  fun `every wear-os-samples face round trips with the projection, holding less raw xml`() {
    val samples =
      generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "ui-builder-export/src/jvmTest/resources/wear-os-samples") }
        .first { it.isDirectory }
        .listFiles { f -> f.isDirectory }!!
        .sortedBy { it.name }
    assertTrue(samples.size > 5)
    var withRaw = 0
    var withoutRaw = 0
    for (sample in samples) {
      val xml = File(sample, "raw/watchface.xml").readText()
      val plain =
        assertIs<WatchFaceXmlImporter.Result.Imported>(
          WatchFaceXmlImporter.import(xml, WatchFaceXmlImporter.Options(wffVersion = 5)),
          sample.name,
        )
      val imported = import(xml)
      assertEquals(
        WffXmlParser.parse(xml),
        WffXmlParser.parse(
          assertIs<WatchFaceXmlExporter.Result.Emitted>(
              WatchFaceXmlExporter.export(
                imported.document,
                WatchFaceXmlExporter.Options(projection = publishedProjection, lenient = true),
              ),
            )
            .xml,
        ),
        sample.name,
      )
      withRaw += plain.document.nodes.values.count { it.componentId == WatchFaceXmlExporter.RAW }
      withoutRaw += imported.raws()
    }
    assertTrue(withoutRaw < withRaw, "raw nodes: $withoutRaw with the projection, $withRaw without")
  }

  @Test
  fun `an animation inside a transform is a builtin`() {
    val imported =
      roundTrip(
        """
        <Group name="g" x="0" y="0" width="450" height="450">
          <Transform target="alpha" value="[SECOND] % 2 * 255"><Animation duration="0.3" interpolation="CUBIC_BEZIER" controls="0.4 0 0.2 1" repeat="-1" fps="30"/></Transform>
        </Group>
        """
          .trimIndent(),
      )
    assertEquals(0, imported.raws(), imported.warnings.toString())
    val animation = imported.nodes("wff/animation").single()
    assertEquals("0.4 0 0.2 1", animation.text("controls"))
    val edited = export(imported.document.set(animation, "duration", "float", JsonPrimitive(1.5)))
    assertTrue("""<Animation duration="1.5"""" in edited, edited)
  }
}
