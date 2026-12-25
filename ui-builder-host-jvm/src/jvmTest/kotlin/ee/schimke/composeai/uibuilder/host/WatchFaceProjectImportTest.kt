package ee.schimke.composeai.uibuilder.host

import de.infix.testBalloon.framework.core.testSuite
import ee.schimke.composeai.uibuilder.export.WatchFaceXmlExporter
import ee.schimke.composeai.uibuilder.export.toDesignDocumentV1
import ee.schimke.composeai.uibuilder.export.toUiBuilderDocument
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A Watch Face Format project on disk read into one self-contained design. */
val WatchFaceProjectImportTest by testSuite {
  testFixture {
    object {
      val root: Path = Files.createTempDirectory("watch-face-import")

      fun cleanUp() = root.toFile().deleteRecursively().let {}

      /** `my-face/app/src/main/{AndroidManifest.xml,res/…}`, as an Android project lays it out. */
      fun project(version: Int? = 2): Path {
        val main = root.resolve("my-face/app/src/main").createDirectories()
        version?.let {
          main
            .resolve("AndroidManifest.xml")
            .writeText(
              """
          <manifest xmlns:android="http://schemas.android.com/apk/res/android">
            <application>
              <property android:name="com.google.wear.watchface.format.version" android:value="$it"/>
            </application>
          </manifest>
          """
                .trimIndent(),
            )
        }
        main.resolve("res/raw").createDirectories().resolve("watchface.xml").writeText(face)
        main.resolve("res/drawable-nodpi").createDirectories().resolve("dial.png").writeBytes(png)
        main.resolve("res/font").createDirectories().resolve("seg7.ttf").writeBytes(byteArrayOf(0))
        return root.resolve("my-face")
      }
    }
  }
    .closeWith { cleanUp() }
    .asContextForEach {
      test("a project directory imports with its bitmaps embedded and its manifest's version") {
        val imported =
          assertIs<WatchFaceProjectImport.Result.Imported>(WatchFaceProjectImport.import(project()))
        val document = imported.document
        assertEquals("my-face", document.id)
        assertEquals("My Face", document.title)
        assertEquals(
          WatchFaceXmlExporter.CATALOG_SYSTEM_ID,
          document.catalogPin.getValue("systemId").jsonPrimitive.content,
        )
        val scene = document.nodes.getValue(document.roots.single())
        assertEquals(
          "2",
          (scene.properties.getValue("wffVersion") as JsonObject)["value"].toString(),
        )
        // The named bitmap and font file, embedded by content; the missing bitmap, the
        // complication's
        // own image and the system family are not.
        assertEquals(setOf("dial", "seg7"), document.assets.keys)
        assertEquals(
          "font/ttf",
          document.assets.getValue("seg7").jsonObject.getValue("mediaType").jsonPrimitive.content,
        )
        val dial = document.assets.getValue("dial").jsonObject
        assertEquals("image/png", dial.getValue("mediaType").jsonPrimitive.content)
        assertTrue(dial.getValue("contentDigest").jsonPrimitive.content.startsWith("sha256:"))
        assertEquals(
          png.toList(),
          Base64.getDecoder()
            .decode(dial.getValue("source").jsonObject.getValue("base64").jsonPrimitive.content)
            .toList(),
        )
        assertTrue(imported.notes.any { "missing_logo" in it }, imported.notes.toString())
        assertTrue(imported.notes.any { "fonts embedded: seg7" in it }, imported.notes.toString())
        // A design file that reads back as the same document, its assets included.
        val file = root.resolve("my-face.uid")
        DesignFiles.write(file, document.toDesignDocumentV1())
        val reread = DesignFiles.decode(Files.readString(file)).toUiBuilderDocument()
        assertEquals(document.nodes, reread.nodes)
        assertEquals(document.assets, reread.assets)
      }

      test("the XML file itself imports, pinned to rc-watchface when asked") {
        val xml = project(version = null).resolve("app/src/main/res/raw/watchface.xml")
        val imported =
          assertIs<WatchFaceProjectImport.Result.Imported>(
            WatchFaceProjectImport.import(
              xml,
              WatchFaceProjectImport.Options(
                catalogSystemId = WatchFaceProjectImport.RC_WATCHFACE,
              ),
            ),
          )
        assertEquals(
          WatchFaceProjectImport.RC_WATCHFACE,
          imported.document.catalogPin.getValue("systemId").jsonPrimitive.content,
        )
        assertTrue(imported.notes.any { "format version" in it }, imported.notes.toString())
      }

      test("a directory with no face and malformed XML are failures") {
        root.resolve("empty").createDirectories()
        assertIs<WatchFaceProjectImport.Result.Failed>(
          WatchFaceProjectImport.import(root.resolve("empty")),
        )
        val broken =
          root.resolve("broken.xml").also { it.writeText("<WatchFace>\n<Scene>\n</WatchFace>") }
        val failed =
          assertIs<WatchFaceProjectImport.Result.Failed>(WatchFaceProjectImport.import(broken))
        assertTrue(failed.reasons.single().startsWith("broken.xml:3:"), failed.reasons.toString())
      }

      test("references and the manifest version are read however their attributes are written") {
        val main = root.resolve("spelled/app/src/main").createDirectories()
        main
          .resolve("AndroidManifest.xml")
          .writeText(
            """
            <manifest xmlns:android="http://schemas.android.com/apk/res/android">
              <application>
                <property android:value="3" android:name="com.google.wear.watchface.format.version"/>
              </application>
            </manifest>
            """
              .trimIndent(),
          )
        main
          .resolve("res/raw")
          .createDirectories()
          .resolve("watchface.xml")
          .writeText(
            """
            <WatchFace width="450" height="450">
              <Scene>
                <PartImage x="0" y="0" width="450" height="450"><Image resource = 'dial'/></PartImage>
                <PartText x="100" y="200" width="250" height="60">
                  <Text><Font family='dial' size="48" color="#ffffffff">88</Font></Text>
                </PartText>
              </Scene>
            </WatchFace>
            """
              .trimIndent(),
          )
        main.resolve("res/drawable").createDirectories().resolve("dial.png").writeBytes(png)
        main.resolve("res/font").createDirectories().resolve("dial.ttf").writeBytes(byteArrayOf(0))
        val imported =
          assertIs<WatchFaceProjectImport.Result.Imported>(
            WatchFaceProjectImport.import(root.resolve("spelled")),
          )
        val scene = imported.document.nodes.getValue(imported.document.roots.single())
        assertEquals(
          "3",
          (scene.properties.getValue("wffVersion") as JsonObject)["value"].toString(),
        )
        // The bitmap is found despite its quoting, and the same-named font does not replace it.
        val dial = imported.document.assets.getValue("dial").jsonObject
        assertEquals("image/png", dial.getValue("mediaType").jsonPrimitive.content)
        assertTrue(
          imported.notes.any { "fonts not embedded" in it && "dial" in it },
          imported.notes.toString(),
        )
      }
    }
}

/** The smallest PNG: one transparent pixel. */
private val png: ByteArray =
  Base64.getDecoder()
    .decode(
      "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==",
    )

private val face =
  """
  <WatchFace width="450" height="450">
    <Metadata key="CLOCK_TYPE" value="DIGITAL"/>
    <Scene backgroundColor="#ff000000">
      <PartImage x="0" y="0" width="450" height="450">
        <Image resource="dial"/>
      </PartImage>
      <PartImage x="100" y="100" width="50" height="50">
        <Image resource="missing_logo"/>
      </PartImage>
      <PartText x="100" y="200" width="250" height="60">
        <Text><Font family="seg7" size="48" color="#ffffffff"><Template>%s<Parameter expression="[HOUR_0_23_Z]"/></Template></Font></Text>
      </PartText>
      <PartText x="100" y="260" width="250" height="40">
        <Text><Font family="SYNC_TO_DEVICE" size="24" color="#ffffffff"><Template>%s<Parameter expression="[MINUTE_Z]"/></Template></Font></Text>
      </PartText>
      <ComplicationSlot x="160" y="318" width="130" height="70" slotId="0" supportedTypes="SHORT_TEXT">
        <BoundingBox x="0" y="0" width="130" height="70"/>
        <Complication type="SHORT_TEXT">
          <PartImage x="0" y="0" width="70" height="70">
            <Image resource="[COMPLICATION.SMALL_IMAGE]"/>
          </PartImage>
        </Complication>
      </ComplicationSlot>
    </Scene>
  </WatchFace>
  """
    .trimIndent()
