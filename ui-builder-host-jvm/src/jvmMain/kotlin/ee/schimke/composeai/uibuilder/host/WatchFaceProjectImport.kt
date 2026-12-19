package ee.schimke.composeai.uibuilder.host

import ee.schimke.composeai.uibuilder.export.UiBuilderDocument
import ee.schimke.composeai.uibuilder.export.WatchFaceXmlExporter
import ee.schimke.composeai.uibuilder.export.WatchFaceXmlImporter
import ee.schimke.composeai.uibuilder.export.XmlProjection
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Base64
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.w3c.dom.Element

/**
 * A Watch Face Format project on disk read into one self-contained design, with no server: the
 * `watchface.xml` through [WatchFaceXmlImporter], and every bitmap its `resource` attributes name
 * embedded in the design's asset registry, so the canvas draws the face's own pictures.
 *
 * The source is a `watchface.xml` (or any other face XML in `res/raw`), or a directory holding one
 * under `res/raw/` — an Android project, a module, or an unpacked APK's resources. The format
 * version comes from the `com.google.wear.watchface.format.version` property of the manifest beside
 * `res/` when there is one.
 *
 * The font files its `<Font family>` attributes name (`res/font/<family>.ttf` or `.otf`) are
 * embedded the same way, under the family's name, so the canvas draws that text in the face's own
 * typeface. A family that is not a file of the project (`SYNC_TO_DEVICE`, a system font) is left to
 * the canvas's default.
 */
object WatchFaceProjectImport {
  data class Options(
    /** `wff-watchface`, or [RC_WATCHFACE], where the face can be given layout states. */
    val catalogSystemId: String = WatchFaceXmlExporter.CATALOG_SYSTEM_ID,
    /** The format version; read from the manifest, else the exporter's default, when null. */
    val wffVersion: Int? = null,
    val designId: String? = null,
    val title: String? = null,
    /** The catalog's declared XML projection, when the host has the catalog to read it from. */
    val projection: XmlProjection? = null,
  )

  sealed interface Result {
    /**
     * @param warnings what the importer kept as raw XML.
     * @param notes what else a person should know: missing or skipped resources, layout states.
     */
    data class Imported(
      val document: UiBuilderDocument,
      val source: Path,
      val warnings: List<String>,
      val notes: List<String>,
    ) : Result

    data class Failed(val reasons: List<String>) : Result
  }

  /** The Remote Compose superset of `wff-watchface`, where a face can have layout states. */
  const val RC_WATCHFACE = "rc-watchface"

  private const val VERSION_PROPERTY = "com.google.wear.watchface.format.version"
  private val IMAGE_TYPES =
    mapOf(
      "png" to "image/png",
      "webp" to "image/webp",
      "jpg" to "image/jpeg",
      "jpeg" to "image/jpeg",
    )
  private val FONT_TYPES = mapOf("ttf" to "font/ttf", "otf" to "font/otf")

  fun import(source: Path, options: Options = Options()): Result {
    val xmlFile =
      findFace(source)
        ?: return Result.Failed(
          listOf("$source is neither a watch face XML file nor a directory with a face in res/raw"),
        )
    val res = xmlFile.parent?.parent?.takeIf { it.name == "res" || it.resolve("raw").isDirectory() }
    val version = options.wffVersion ?: res?.let(::manifestVersion)
    val catalog = options.catalogSystemId
    if (catalog != WatchFaceXmlExporter.CATALOG_SYSTEM_ID && catalog != RC_WATCHFACE)
      return Result.Failed(listOf("$catalog is not a watch face catalog"))
    val id = options.designId ?: slug(projectName(xmlFile))
    val imported =
      WatchFaceXmlImporter.import(
        Files.readString(xmlFile),
        WatchFaceXmlImporter.Options(
          wffVersion = version ?: WatchFaceXmlExporter.DEFAULT_WFF_VERSION,
          id = id,
          title = options.title ?: title(projectName(xmlFile)),
          projection = options.projection,
        ),
      )
    if (imported is WatchFaceXmlImporter.Result.Failed)
      return Result.Failed(
        imported.reasons.map { reason ->
          if (imported.line != null) "${xmlFile.name}:${imported.line}:${imported.column}: $reason"
          else reason
        },
      )
    imported as WatchFaceXmlImporter.Result.Imported
    val notes = mutableListOf<String>()
    if (version == null)
      notes +=
        "no manifest names the format version; imported as WFF ${WatchFaceXmlExporter.DEFAULT_WFF_VERSION}"

    // The bitmaps the face names, embedded by content.
    // Read from the parsed XML, so any spelling of an attribute counts; `[COMPLICATION.…]` and the
    // like are the watch's own images, not files.
    val faceXml = parseXml(xmlFile)
    val names =
      faceXml
        ?.let { attributeValues(it, "resource") }
        .orEmpty()
        .filterNot { it.startsWith("[") }
        .toSortedSet()
    val assets = linkedMapOf<String, kotlinx.serialization.json.JsonElement>()
    val missing = mutableListOf<String>()
    val notImages = mutableListOf<String>()
    for (name in names) {
      val file = res?.let { findResource(it, name) }
      when {
        file == null -> missing += name
        file.extension.lowercase() !in IMAGE_TYPES -> notImages += "$name (${file.extension})"
        else -> assets[name] = embedded(file, IMAGE_TYPES.getValue(file.extension.lowercase()))
      }
    }
    if (assets.isNotEmpty()) notes += "${assets.size} bitmaps embedded"
    if (missing.isNotEmpty())
      notes +=
        "${missing.size} resources not found under ${res ?: "res/"}, drawn as placeholders: " +
          missing.take(8).joinToString() +
          if (missing.size > 8) ", …" else ""
    if (notImages.isNotEmpty()) notes += "not embedded (not a bitmap): ${notImages.joinToString()}"
    // The face's own typefaces, by the family name its texts give.
    val families = faceXml?.let { attributeValues(it, "family") }.orEmpty().toSortedSet()
    val fonts = families.mapNotNull { family ->
      val file =
        res
          ?.resolve("font")
          ?.takeIf { it.isDirectory() }
          ?.let { dir ->
            FONT_TYPES.keys.map { dir.resolve("$family.$it") }.firstOrNull { it.isRegularFile() }
          } ?: return@mapNotNull null
      family to embedded(file, FONT_TYPES.getValue(file.extension.lowercase()))
    }
    // Android scopes resource names by type, but a design's asset keys are one namespace: a font
    // named like one of the face's bitmaps keeps the bitmap, and its text the canvas default.
    val (clashing, embeddedFonts) = fonts.partition { it.first in assets }
    assets.putAll(embeddedFonts)
    if (embeddedFonts.isNotEmpty())
      notes += "fonts embedded: ${embeddedFonts.joinToString { it.first }}"
    if (clashing.isNotEmpty())
      notes +=
        "fonts not embedded, as a bitmap has the same name: ${clashing.joinToString { it.first }}"

    val document =
      imported.document.copy(
        assets = JsonObject(imported.document.assets + assets),
        catalogPin = pin(imported.document.catalogPin, catalog),
      )
    return Result.Imported(document, xmlFile, imported.warnings, notes)
  }

  /** The face [source] names: itself, or the `res/raw/watchface.xml` (else first face) under it. */
  internal fun findFace(source: Path): Path? {
    if (source.isRegularFile()) return source
    if (!source.isDirectory()) return null
    val faces =
      Files.walk(source).use { paths ->
        paths
          .filter { it.isRegularFile() && it.extension == "xml" && it.parent?.name == "raw" }
          .filter { !it.toString().contains("/build/") && isFace(it) }
          .toList()
      }
    return faces
      .sortedWith(
        compareBy<Path>(
          { it.nameWithoutExtension != "watchface" },
          { it.nameCount },
          { it.toString() },
        ),
      )
      .firstOrNull()
  }

  private fun isFace(path: Path): Boolean =
    Files.newBufferedReader(path).use { reader ->
      val head = CharArray(4096)
      val read = reader.read(head)
      read > 0 && String(head, 0, read).contains("<WatchFace")
    }

  private fun findResource(res: Path, name: String): Path? =
    Files.list(res)
      .use { dirs ->
        dirs
          .filter {
            it.isDirectory() && (it.name.startsWith("drawable") || it.name.startsWith("mipmap"))
          }
          .sorted(
            // nodpi and the plain folder first: a face's bitmaps are drawn at their own size.
            compareBy<Path>(
              { it.name != "drawable-nodpi" && it.name != "drawable" },
              { it.name },
            ),
          )
          .toList()
      }
      .firstNotNullOfOrNull { dir ->
        Files.list(dir).use { files ->
          files.filter { it.nameWithoutExtension == name }.sorted().toList().firstOrNull()
        }
      }
      ?: res
        .resolve("font")
        .takeIf { it.isDirectory() }
        ?.let { dir ->
          Files.list(dir).use { files ->
            files.filter { it.nameWithoutExtension == name }.toList().firstOrNull()
          }
        }

  private fun embedded(file: Path, mediaType: String): JsonObject {
    val bytes = Files.readAllBytes(file)
    val digest =
      "sha256:" +
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    return JsonObject(
      mapOf(
        "mediaType" to JsonPrimitive(mediaType),
        "contentDigest" to JsonPrimitive(digest),
        "source" to
          JsonObject(
            mapOf(
              "type" to JsonPrimitive("embedded"),
              "base64" to JsonPrimitive(Base64.getEncoder().encodeToString(bytes)),
            ),
          ),
      ),
    )
  }

  private fun manifestVersion(res: Path): Int? {
    val manifest =
      res.parent?.resolve("AndroidManifest.xml")?.takeIf { it.isRegularFile() } ?: return null
    val root = parseXml(manifest) ?: return null
    // The `<property>` that names the version, whatever order its attributes are written in.
    val properties = root.getElementsByTagName("property")
    for (index in 0 until properties.length) {
      val property = properties.item(index) as Element
      if (property.getAttribute("android:name") == VERSION_PROPERTY)
        return property.getAttribute("android:value").trim().toIntOrNull()
    }
    return null
  }

  /** [file] parsed as XML with no DTD or external entities, or null when it does not parse. */
  private fun parseXml(file: Path): Element? = runCatching {
    val factory = DocumentBuilderFactory.newInstance()
    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    factory.isXIncludeAware = false
    factory.isExpandEntityReferences = false
    Files.newInputStream(file).use { factory.newDocumentBuilder().parse(it).documentElement }
  }
    .getOrNull()

  /** Every value of attribute [name] on [root] and the elements under it, trimmed. */
  private fun attributeValues(root: Element, name: String): List<String> = buildList {
    fun walk(element: Element) {
      element.getAttribute(name).trim().takeIf { it.isNotEmpty() }?.let(::add)
      val children = element.childNodes
      for (index in 0 until children.length) (children.item(index) as? Element)?.let(::walk)
    }
    walk(root)
  }

  /** The project's directory name: `casino-gshark` for `casino-gshark/app/src/main/res/raw/…`. */
  private fun projectName(xml: Path): String {
    val parts = generateSequence(xml.toAbsolutePath().parent) { it.parent }.map { it.name }.toList()
    val skip = setOf("raw", "res", "main", "src", "app", "wear", "watchface", "")
    return parts.firstOrNull { it !in skip } ?: xml.nameWithoutExtension
  }

  private fun slug(name: String): String =
    name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "imported-watch-face" }

  private fun title(name: String): String =
    name
      .split(Regex("[-_ ]+"))
      .filter { it.isNotEmpty() }
      .joinToString(" ") {
        it.replaceFirstChar(Char::uppercaseChar)
      }

  private fun pin(pin: JsonObject, systemId: String): JsonObject {
    val current = pin["systemId"]?.jsonPrimitive?.contentOrNull
    if (current == systemId) return pin
    return JsonObject(
      pin +
        mapOf(
          "systemId" to JsonPrimitive(systemId),
          "catalogRevision" to JsonPrimitive("$systemId-v1"),
        ),
    )
  }
}
