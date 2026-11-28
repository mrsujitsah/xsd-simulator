package com.example.simulator.engine

import org.w3c.dom.Element
import org.w3c.dom.ls.LSInput
import org.w3c.dom.ls.LSResourceResolver
import java.nio.file.Files
import java.nio.file.Path
import javax.xml.XMLConstants
import javax.xml.namespace.QName
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.stream.StreamSource
import javax.xml.validation.Schema
import javax.xml.validation.SchemaFactory

const val XS = XMLConstants.W3C_XML_SCHEMA_NS_URI

class SimulatorException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** Settings of the schema document in which a component was declared. */
data class SchemaDoc(val namespace: String, val qualifiedElements: Boolean, val qualifiedAttributes: Boolean)

data class Node(val element: Element, val doc: SchemaDoc)

/** Index of all global components of one XSD and everything it includes or imports. */
class XsdModel private constructor(private val xsdDir: Path) {
    val elements = LinkedHashMap<QName, Node>()
    val types = HashMap<QName, Node>()
    val groups = HashMap<QName, Node>()
    val attributes = HashMap<QName, Node>()
    val attributeGroups = HashMap<QName, Node>()
    /** Global elements declared in the entry file itself: the possible roots. */
    val roots = ArrayList<QName>()
    lateinit var schema: Schema
        private set
    private val visited = HashSet<Pair<Path, String>>()

    private fun read(file: Path, inheritedNamespace: String, entry: Boolean) {
        if (!visited.add(file to inheritedNamespace)) return
        val root = Files.newInputStream(file).use { secureBuilder().parse(it).documentElement }
        val doc = SchemaDoc(
            root.getAttribute("targetNamespace").ifEmpty { inheritedNamespace },
            root.getAttribute("elementFormDefault") == "qualified",
            root.getAttribute("attributeFormDefault") == "qualified",
        )
        for (child in root.children()) {
            val name = QName(doc.namespace, child.getAttribute("name"))
            val node = Node(child, doc)
            when (child.localName) {
                "include" -> follow(file, child, doc.namespace)
                "import" -> follow(file, child, "")
                "redefine", "override" -> throw SimulatorException("xs:${child.localName} is not supported")
                "element" -> { elements[name] = node; if (entry) roots.add(name) }
                "simpleType", "complexType" -> types[name] = node
                "group" -> groups[name] = node
                "attribute" -> attributes[name] = node
                "attributeGroup" -> attributeGroups[name] = node
            }
        }
    }

    private fun follow(from: Path, ref: Element, namespace: String) {
        val location = ref.getAttribute("schemaLocation")
        if (location.isEmpty()) return
        read(confine(from.parent, location), namespace, false)
    }

    /** XSDs may only reference files inside the configured XSD directory. */
    private fun confine(base: Path, location: String): Path {
        if (location.contains("://") || location.startsWith("file:")) {
            throw SimulatorException("URL schema locations are blocked: $location (copy the file into the XSD directory)")
        }
        val target = base.resolve(location).normalize()
        if (!Files.isRegularFile(target)) throw SimulatorException("Referenced XSD not found: $location")
        if (!target.toRealPath().startsWith(xsdDir)) throw SimulatorException("XSD reference leaves the XSD directory: $location")
        return target.toRealPath()
    }

    private fun compile(entry: Path) {
        val factory = SchemaFactory.newInstance(XS)
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "")
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "file")
        factory.resourceResolver = LSResourceResolver { _, _, publicId, systemId, baseUri ->
            if (systemId == null) return@LSResourceResolver null
            val base = if (baseUri == null) entry.parent else Path.of(java.net.URI(baseUri)).parent
            val file = confine(base, systemId)
            FileInput(file, publicId)
        }
        schema = factory.newSchema(StreamSource(entry.toFile()))
    }

    private class FileInput(private val file: Path, private val publicIdValue: String?) : LSInput {
        override fun getByteStream() = Files.readAllBytes(file).inputStream()
        override fun getSystemId() = file.toUri().toString()
        override fun getBaseURI() = file.toUri().toString()
        override fun getPublicId() = publicIdValue
        override fun getCharacterStream() = null
        override fun getStringData() = null
        override fun getEncoding() = null
        override fun getCertifiedText() = false
        override fun setByteStream(s: java.io.InputStream?) {}
        override fun setSystemId(s: String?) {}
        override fun setBaseURI(s: String?) {}
        override fun setPublicId(s: String?) {}
        override fun setCharacterStream(r: java.io.Reader?) {}
        override fun setStringData(s: String?) {}
        override fun setEncoding(s: String?) {}
        override fun setCertifiedText(b: Boolean) {}
    }

    companion object {
        fun load(xsdDir: Path, entry: Path): XsdModel {
            try {
                val model = XsdModel(xsdDir.toRealPath())
                val file = entry.toRealPath()
                if (!file.startsWith(model.xsdDir)) throw SimulatorException("XSD is outside the XSD directory")
                model.read(file, "", true)
                model.compile(file)
                return model
            } catch (e: SimulatorException) {
                throw e
            } catch (e: Exception) {
                throw SimulatorException("Cannot load ${entry.fileName}: ${e.message}", e)
            }
        }

        fun secureBuilder() = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }.newDocumentBuilder()
    }
}

fun Element.children(): List<Element> {
    val list = ArrayList<Element>()
    var node = firstChild
    while (node != null) {
        if (node is Element && node.namespaceURI == XS && node.localName != "annotation") list.add(node)
        node = node.nextSibling
    }
    return list
}

fun Element.child(vararg names: String): Element? = children().firstOrNull { it.localName in names }

fun Element.attr(name: String): String? = if (hasAttribute(name)) getAttribute(name) else null

/** Resolves a "prefix:local" reference using the namespace declarations in scope. */
fun Element.qname(value: String): QName {
    val prefix = value.substringBefore(':', "")
    val namespace = lookupNamespaceURI(prefix.ifEmpty { null }) ?: ""
    return QName(namespace, value.substringAfter(':'))
}
