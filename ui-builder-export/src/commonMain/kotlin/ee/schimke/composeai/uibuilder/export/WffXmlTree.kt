package ee.schimke.composeai.uibuilder.export

import ee.schimke.watchface.wff.WffAttribute
import ee.schimke.watchface.wff.WffElement
import ee.schimke.watchface.wff.WffNode
import ee.schimke.watchface.wff.WffXmlWriter

/*
 * The XML tree [XmlProjection] reads and writes, named for what it is. wff-core's model is a plain
 * XML tree (elements, attributes, text, CDATA, comments) with a deterministic writer; this file is
 * the one place the generic projection meets it, so the projection names no format.
 */

/** An XML element: a name, ordered attributes and children. */
typealias XmlElement = WffElement

/** A node of an XML tree: an element, text, CDATA or a comment. */
typealias XmlNode = WffNode

/** One `name="value"` attribute. */
typealias XmlAttribute = WffAttribute

/** Writes an element as XML text. */
internal fun writeXml(element: XmlElement): String = WffXmlWriter.write(element)
