package com.example.simulator.engine

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.concurrent.ThreadLocalRandom
import javax.xml.namespace.QName

/** A simple type flattened to its built-in base plus the restrictions along the way. */
data class SimpleSpec(
    val builtin: String,
    val facets: Map<String, String> = emptyMap(),
    val enumeration: List<String> = emptyList(),
    val patterns: List<String> = emptyList(),
    val listItem: SimpleSpec? = null,
)

class ValueGenerator(private val model: XsdModel) {
    private var ids = 0
    private var lastId: String? = null

    fun reset() { ids = 0; lastId = null }

    fun spec(type: QName): SimpleSpec {
        if (type.namespaceURI == XS) return when (type.localPart) {
            "NMTOKENS", "IDREFS", "ENTITIES" ->
                SimpleSpec("list", listItem = SimpleSpec(type.localPart.removeSuffix("S")))
            else -> SimpleSpec(type.localPart)
        }
        val node = model.types[type] ?: throw SimulatorException("Unknown type $type")
        return spec(node)
    }

    fun spec(node: Node, depth: Int = 0): SimpleSpec {
        if (depth > 30) throw SimulatorException("Simple type definition is circular")
        val e = node.element
        e.child("list")?.let { list ->
            val item = list.attr("itemType")?.let { spec(list.qname(it)) }
                ?: spec(Node(list.child("simpleType")!!, node.doc), depth + 1)
            return SimpleSpec("list", listItem = item)
        }
        e.child("union")?.let { union ->
            val first = union.attr("memberTypes")?.trim()?.split(Regex("\\s+"))?.firstOrNull()
            return if (first != null) spec(union.qname(first))
            else spec(Node(union.child("simpleType")!!, node.doc), depth + 1)
        }
        val restriction = e.child("restriction") ?: throw SimulatorException("Unsupported simple type")
        return restrict(restriction, node.doc, depth)
    }

    fun restrict(restriction: org.w3c.dom.Element, doc: SchemaDoc, depth: Int = 0): SimpleSpec {
        val base = restriction.attr("base")?.let { spec(restriction.qname(it)) }
            ?: spec(Node(restriction.child("simpleType")!!, doc), depth + 1)
        val facets = HashMap(base.facets)
        val enums = ArrayList<String>()
        val patterns = ArrayList<String>()
        for (facet in restriction.children()) {
            val value = facet.attr("value") ?: continue
            when (facet.localName) {
                "enumeration" -> enums.add(value)
                "pattern" -> patterns.add(value)
                else -> facets[facet.localName] = value
            }
        }
        return base.copy(
            facets = facets,
            enumeration = enums.ifEmpty { base.enumeration },
            patterns = patterns.ifEmpty { base.patterns },
        )
    }

    fun generate(s: SimpleSpec, path: String): String {
        if (s.enumeration.isNotEmpty()) return s.enumeration.random()
        if (s.builtin == "list") {
            val n = s.facets["length"]?.toInt() ?: maxOf(s.facets["minLength"]?.toInt() ?: 1, 1)
            return (1..n).joinToString(" ") { generate(s.listItem!!, path) }
        }
        if (s.patterns.isNotEmpty()) return fromPattern(s, path)
        val now = Instant.now().truncatedTo(ChronoUnit.SECONDS)
        val today = LocalDate.now(ZoneOffset.UTC)
        return when (s.builtin) {
            "boolean" -> listOf("true", "false").random()
            "decimal", "float", "double" -> number(s, null, null, 2)
            "integer" -> number(s, null, null, 0)
            "long" -> number(s, "-9223372036854775808", "9223372036854775807", 0)
            "int" -> number(s, "-2147483648", "2147483647", 0)
            "short" -> number(s, "-32768", "32767", 0)
            "byte" -> number(s, "-128", "127", 0)
            "unsignedLong" -> number(s, "0", "18446744073709551615", 0)
            "unsignedInt" -> number(s, "0", "4294967295", 0)
            "unsignedShort" -> number(s, "0", "65535", 0)
            "unsignedByte" -> number(s, "0", "255", 0)
            "nonNegativeInteger" -> number(s, "0", null, 0)
            "positiveInteger" -> number(s, "1", null, 0)
            "nonPositiveInteger" -> number(s, null, "0", 0)
            "negativeInteger" -> number(s, null, "-1", 0)
            "dateTime" -> s.facets["minInclusive"] ?: now.toString()
            "date" -> s.facets["minInclusive"] ?: today.toString()
            "time" -> s.facets["minInclusive"] ?: LocalTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS).toString()
                .let { if (it.length == 5) "$it:00" else it }
            "gYear" -> today.year.toString()
            "gYearMonth" -> today.toString().substring(0, 7)
            "gMonth" -> "--" + today.toString().substring(5, 7)
            "gDay" -> "---" + today.toString().substring(8)
            "gMonthDay" -> "--" + today.toString().substring(5)
            "duration" -> "PT${(1..59).random()}S"
            "anyURI" -> text(s, "urn:sim:${(1000..9999).random()}")
            "hexBinary" -> "0A".repeat(s.facets["length"]?.toInt() ?: s.facets["minLength"]?.toInt() ?: 4)
            "base64Binary" -> java.util.Base64.getEncoder()
                .encodeToString(ByteArray(s.facets["length"]?.toInt() ?: s.facets["minLength"]?.toInt() ?: 6))
            "ID" -> "id${++ids}".also { lastId = it }
            "IDREF" -> lastId ?: "id1"
            "language" -> "en"
            "QName", "NOTATION", "ENTITY" -> throw SimulatorException("$path: type ${s.builtin} needs a rule")
            else -> text(s, "sim" + (1000..9999).random())
        }
    }

    private fun text(s: SimpleSpec, sample: String): String {
        val exact = s.facets["length"]?.toInt()
        val min = exact ?: s.facets["minLength"]?.toInt() ?: 0
        val max = exact ?: s.facets["maxLength"]?.toInt() ?: maxOf(min, sample.length)
        return sample.padEnd(min, 'x').take(max)
    }

    private fun fromPattern(s: SimpleSpec, path: String): String {
        val min = s.facets["length"]?.toInt() ?: s.facets["minLength"]?.toInt() ?: 0
        val max = s.facets["length"]?.toInt() ?: s.facets["maxLength"]?.toInt() ?: Int.MAX_VALUE
        for (pattern in s.patterns) {
            val sampler = PatternSample(pattern)
            repeat(100) { i ->
                val value = sampler.generate(i / 5)
                if (value != null && value.length in min..max) return value
            }
        }
        throw SimulatorException("$path: cannot generate pattern ${s.patterns}; add a rule such as $path=fixed:VALUE")
    }

    private fun number(s: SimpleSpec, typeMin: String?, typeMax: String?, defaultScale: Int): String {
        var scale = s.facets["fractionDigits"]?.toInt()?.coerceAtMost(defaultScale) ?: defaultScale
        // Exclusive bounds closer together than the default precision need more decimals.
        val bounds = listOfNotNull(
            s.facets["minInclusive"], s.facets["maxInclusive"], s.facets["minExclusive"], s.facets["maxExclusive"],
        ).map { BigDecimal(it) }
        if (defaultScale > 0 && s.facets["fractionDigits"] == null) {
            scale = maxOf(scale, (bounds.maxOfOrNull { it.scale() } ?: 0) + 1)
        }
        val step = BigDecimal.ONE.movePointLeft(scale)
        var low = listOfNotNull(
            typeMin?.let { BigDecimal(it) },
            s.facets["minInclusive"]?.let { BigDecimal(it) },
            s.facets["minExclusive"]?.let { BigDecimal(it) + step },
        ).maxOrNull()
        var high = listOfNotNull(
            typeMax?.let { BigDecimal(it) },
            s.facets["maxInclusive"]?.let { BigDecimal(it) },
            s.facets["maxExclusive"]?.let { BigDecimal(it) - step },
        ).minOrNull()
        s.facets["totalDigits"]?.let {
            val limit = BigDecimal.ONE.movePointRight(it.toInt() - scale) - step
            low = low?.max(limit.negate()) ?: limit.negate()
            high = high?.min(limit) ?: limit
        }
        // Keep values small and readable when the XSD gives very wide or no limits.
        val span = BigDecimal(100)
        val from = low?.takeIf { it > span.negate() * BigDecimal.TEN }
            ?: high?.let { minOf(BigDecimal.ZERO, it - span) } ?: BigDecimal.ZERO
        val start = low?.let { maxOf(it, from) } ?: from
        val end = high?.let { minOf(it, start + span) } ?: (start + span)
        val random = BigDecimal.valueOf(ThreadLocalRandom.current().nextDouble())
        return (start + (end - start) * random).setScale(scale, RoundingMode.DOWN)
            .max(start.setScale(scale, RoundingMode.CEILING)).toPlainString()
    }
}
