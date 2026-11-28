package com.example.simulator.engine

import org.w3c.dom.Document
import org.xml.sax.SAXException
import java.io.StringReader
import java.io.StringWriter
import javax.xml.XMLConstants
import javax.xml.namespace.QName
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import javax.xml.transform.stream.StreamSource
import org.w3c.dom.Element as El

private const val XSI = XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI
private const val MAX_DEPTH = 8
private const val MAX_ELEMENTS = 10_000

/** Walks the XSD and builds one XML message. Not thread safe except through [generate]. */
class XmlGenerator(private val model: XsdModel, private val rules: Rules) {
    private val values = ValueGenerator(model)
    private lateinit var document: Document
    private var produced = 0

    @Synchronized
    fun generate(): String {
        values.reset()
        produced = 0
        document = XsdModel.secureBuilder().newDocument()
        val root = chooseRoot()
        emit(model.elements.getValue(root), document, "", 0)
        val xml = serialize()
        try {
            model.schema.newValidator().apply {
                setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "")
                setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
            }.validate(StreamSource(StringReader(xml)))
        } catch (e: SAXException) {
            throw SimulatorException("Generated XML does not match the XSD: ${e.message}", e)
        }
        return xml
    }

    private fun chooseRoot(): QName {
        if (model.roots.isEmpty()) throw SimulatorException("The XSD has no global element to use as root")
        val wanted = rules.root ?: return model.roots.first()
        return model.roots.firstOrNull { it.localPart == wanted }
            ?: throw SimulatorException("_root=$wanted not found. Available: ${model.roots.map { it.localPart }}")
    }

    private fun emit(declared: Node, parent: org.w3c.dom.Node, parentPath: String, depth: Int) {
        var node = declared
        var global = parent === document
        node.element.attr("ref")?.let {
            val name = node.element.qname(it)
            node = model.elements[name] ?: throw SimulatorException("Unknown element $name")
            global = true
        }
        if (node.element.getAttribute("abstract") == "true") {
            node = substitute(QName(node.doc.namespace, node.element.getAttribute("name")))
            global = true
        }
        if (++produced > MAX_ELEMENTS || depth > MAX_DEPTH * 3) {
            throw SimulatorException("Message too large or XSD recursion cannot be ended")
        }
        val e = node.element
        val name = e.getAttribute("name")
        val qualified = global || (e.attr("form")?.let { it == "qualified" } ?: node.doc.qualifiedElements)
        val namespace = node.doc.namespace.takeIf { qualified && it.isNotEmpty() }
        val target = document.createElementNS(namespace, name)
        parent.appendChild(target)
        val path = if (parentPath.isEmpty()) name else "$parentPath/$name"

        val typeName = typeNameOf(node)
        val inline = e.child("simpleType", "complexType")
        val complex: Node? = when {
            inline?.localName == "complexType" -> Node(inline, node.doc)
            typeName != null && typeName.namespaceURI != XS ->
                model.types[typeName]?.takeIf { it.element.localName == "complexType" }
            else -> null
        }
        val given = e.attr("fixed") ?: rules.value(path)
        when {
            complex != null -> fillComplex(concrete(complex, typeName, target), target, path, depth, given)
            inline != null -> target.text(given ?: values.generate(values.spec(Node(inline, node.doc)), path))
            typeName != null && !(typeName.namespaceURI == XS && typeName.localPart == "anyType") ->
                target.text(given ?: values.generate(values.spec(typeName), path))
            else -> target.text(given ?: "")
        }
    }

    /** An element without its own type takes the type of its substitution group head. */
    private fun typeNameOf(node: Node): QName? {
        val e = node.element
        e.attr("type")?.let { return e.qname(it) }
        if (e.child("simpleType", "complexType") != null) return null
        val head = e.attr("substitutionGroup")?.let { model.elements[e.qname(it.trim().substringBefore(' '))] }
        return head?.let { typeNameOf(it) }
    }

    private fun substitute(head: QName): Node {
        val members = model.elements.values.filter { n ->
            n.element.attr("substitutionGroup")?.let { n.element.qname(it) } == head &&
                n.element.getAttribute("abstract") != "true"
        }
        return members.randomOrNull() ?: throw SimulatorException("Abstract element $head has no substitute")
    }

    /** For an abstract type, pick a derived type and mark it with xsi:type. */
    private fun concrete(type: Node, name: QName?, target: El): Node {
        if (type.element.getAttribute("abstract") != "true") return type
        val (derivedName, derived) = model.types.entries.firstOrNull { (_, n) ->
            val derivation = n.element.child("complexContent")?.child("extension", "restriction")
            derivation != null && derivation.qname(derivation.getAttribute("base")) == name &&
                n.element.getAttribute("abstract") != "true"
        } ?: throw SimulatorException("Abstract type $name has no concrete subtype")
        val value = if (derivedName.namespaceURI.isEmpty()) derivedName.localPart else {
            target.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns:t", derivedName.namespaceURI)
            "t:${derivedName.localPart}"
        }
        target.setAttributeNS(XSI, "xsi:type", value)
        return derived
    }

    private fun fillComplex(type: Node, target: El, path: String, depth: Int, given: String?) {
        val e = type.element
        val simple = e.child("simpleContent")
        if (simple != null) {
            attributesOf(type, target, path)
            target.text(given ?: values.generate(simpleContent(type), path))
            return
        }
        particlesOf(type, target, path, depth)
        attributesOf(type, target, path)
        if (e.getAttribute("mixed") == "true" && given != null) target.text(given)
    }

    private fun simpleContent(type: Node): SimpleSpec {
        val derivation = type.element.child("simpleContent")!!.child("extension", "restriction")!!
        val base = derivation.qname(derivation.getAttribute("base"))
        val baseType = model.types[base]
        val spec = if (baseType?.element?.localName == "complexType") simpleContent(baseType) else values.spec(base)
        if (derivation.localName == "extension") return spec
        val facets = derivation.children().filter { it.hasAttribute("value") }
        return spec.copy(
            facets = spec.facets + facets.filter { it.localName !in setOf("enumeration", "pattern") }
                .associate { it.localName to it.getAttribute("value") },
            enumeration = facets.filter { it.localName == "enumeration" }.map { it.getAttribute("value") }
                .ifEmpty { spec.enumeration },
        )
    }

    private fun particlesOf(type: Node, target: El, path: String, depth: Int) {
        var body = type.element
        body.child("complexContent")?.let { content ->
            val derivation = content.child("extension", "restriction")!!
            if (derivation.localName == "extension") {
                model.types[derivation.qname(derivation.getAttribute("base"))]
                    ?.let { particlesOf(it, target, path, depth) }
            }
            body = derivation
        }
        body.child("sequence", "choice", "all", "group")?.let { particle(Node(it, type.doc), target, path, depth) }
    }

    private fun particle(node: Node, target: El, path: String, depth: Int) {
        val e = node.element
        val min = e.attr("minOccurs")?.toInt() ?: 1
        val max = e.attr("maxOccurs")?.let { if (it == "unbounded") Int.MAX_VALUE else it.toInt() } ?: 1
        val elementPath = if (e.localName == "element") {
            "$path/" + (e.attr("name") ?: e.getAttribute("ref").substringAfter(':'))
        } else null
        // Optional parts are included once, until recursion gets deep.
        val preferred = elementPath?.let { rules.count(it) } ?: if (depth >= MAX_DEPTH) min else maxOf(min, 1)
        val times = preferred.coerceIn(min, maxOf(min, max))
        if (times > 1000) throw SimulatorException("$path: minOccurs $times is too large")
        repeat(times) {
            when (e.localName) {
                "element" -> emit(node, target, path, depth + 1)
                "sequence", "all" -> e.children().forEach { particle(Node(it, node.doc), target, path, depth) }
                "choice" -> chooseBranch(e)?.let { particle(Node(it, node.doc), target, path, depth) }
                "group" -> {
                    val name = e.qname(e.getAttribute("ref"))
                    val group = model.groups[name] ?: throw SimulatorException("Unknown group $name")
                    val inner = group.element.child("sequence", "choice", "all")!!
                    particle(Node(inner, group.doc), target, path, depth + 1)
                }
                "any" -> if (min > 0) throw SimulatorException("$path: required xs:any is not supported")
            }
        }
    }

    private fun chooseBranch(choice: El): El? =
        choice.children().filter { it.localName != "any" }.randomOrNull()

    private fun attributesOf(type: Node, target: El, path: String) {
        // Collected by name so that a restriction can override or prohibit a base attribute.
        val found = LinkedHashMap<String, Node>()
        collectAttributes(type, found, 0)
        for ((_, node) in found) {
            var decl = node
            val use = node.element.getAttribute("use")
            if (use == "prohibited") continue
            var global = false
            node.element.attr("ref")?.let {
                val name = node.element.qname(it)
                if (name.namespaceURI == XMLConstants.XML_NS_URI) {
                    if (use == "required") target.setAttributeNS(XMLConstants.XML_NS_URI, "xml:${name.localPart}", "en")
                    return@let
                }
                decl = model.attributes[name] ?: throw SimulatorException("Unknown attribute $name")
                global = true
            }
            val a = decl.element
            val name = a.attr("name") ?: continue
            val attributePath = "$path/@$name"
            val value = node.element.attr("fixed") ?: a.attr("fixed") ?: rules.value(attributePath)
                ?: a.child("simpleType")?.let { values.generate(values.spec(Node(it, decl.doc)), attributePath) }
                ?: a.attr("type")?.let { values.generate(values.spec(a.qname(it)), attributePath) }
                ?: "sim"
            val qualified = global || (a.attr("form")?.let { it == "qualified" } ?: decl.doc.qualifiedAttributes)
            if (qualified && decl.doc.namespace.isNotEmpty()) {
                target.setAttributeNS(decl.doc.namespace, "a:$name", value)
            } else target.setAttribute(name, value)
        }
    }

    private fun collectAttributes(type: Node, into: MutableMap<String, Node>, depth: Int) {
        if (depth > 30) throw SimulatorException("Type derivation is circular")
        val content = type.element.child("complexContent", "simpleContent")
        val body = content?.child("extension", "restriction") ?: type.element
        if (content != null) {
            val base = model.types[body.qname(body.getAttribute("base"))]
            if (base?.element?.localName == "complexType") collectAttributes(base, into, depth + 1)
        }
        addAttributes(body, type.doc, into, depth)
    }

    private fun addAttributes(body: El, doc: SchemaDoc, into: MutableMap<String, Node>, depth: Int) {
        if (depth > 30) throw SimulatorException("Attribute groups are circular")
        for (child in body.children()) when (child.localName) {
            "attribute" -> into[child.attr("name") ?: child.getAttribute("ref")] = Node(child, doc)
            "attributeGroup" -> {
                val name = child.qname(child.getAttribute("ref"))
                val group = model.attributeGroups[name] ?: throw SimulatorException("Unknown attribute group $name")
                addAttributes(group.element, group.doc, into, depth + 1)
            }
        }
    }

    private fun El.text(value: String) {
        appendChild(ownerDocument.createTextNode(value))
    }

    private fun serialize(): String {
        val out = StringWriter()
        TransformerFactory.newInstance().newTransformer().apply {
            setOutputProperty(OutputKeys.INDENT, "yes")
            setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "2")
        }.transform(DOMSource(document), StreamResult(out))
        return out.toString()
    }
}
