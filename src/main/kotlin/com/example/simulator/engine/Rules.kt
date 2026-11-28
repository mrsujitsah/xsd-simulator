package com.example.simulator.engine

import java.math.BigDecimal
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicLong

/**
 * Optional value rules from <input-dir>/<schema>.properties.
 * Key: element path (Machine/Temperature), attribute path (Machine/@id) or just the name.
 * Value: fixed:X | oneof:A|B|C | range:60..90 | sequence:1 . "<path>#count" sets repeats.
 */
class Rules(private val values: Map<String, String> = emptyMap()) {
    private val counters = ConcurrentHashMap<String, AtomicLong>()

    val root: String? get() = values["_root"]

    private fun find(path: String): String? = values[path] ?: values[path.substringAfterLast('/')]

    fun count(path: String): Int? = find("$path#count")?.let {
        it.toIntOrNull()?.takeIf { n -> n in 0..1000 } ?: throw SimulatorException("$path#count must be 0..1000")
    }

    fun value(path: String): String? {
        val rule = find(path) ?: return null
        val kind = rule.substringBefore(':')
        val arg = rule.substringAfter(':', "")
        return try {
            when (kind) {
                "fixed" -> arg
                "oneof" -> arg.split('|').random()
                "range" -> range(arg)
                "sequence" -> counters.computeIfAbsent(path) { AtomicLong(arg.toLong()) }.getAndIncrement().toString()
                else -> throw SimulatorException("Unknown rule '$rule' for $path")
            }
        } catch (e: IllegalArgumentException) {
            throw SimulatorException("Bad rule '$rule' for $path", e)
        }
    }

    /** Decimal places follow the way the limits are written: 60..90 is whole, 60.0..90.0 has one. */
    private fun range(arg: String): String {
        val low = BigDecimal(arg.substringBefore("..").trim())
        val high = BigDecimal(arg.substringAfter("..").trim())
        val scale = maxOf(low.scale(), high.scale(), 0)
        val a = low.setScale(scale).unscaledValue().toLong()
        val b = high.setScale(scale).unscaledValue().toLong()
        return BigDecimal.valueOf(ThreadLocalRandom.current().nextLong(a, b + 1), scale).toPlainString()
    }

    companion object {
        fun load(file: Path): Rules {
            if (!Files.isRegularFile(file)) return Rules()
            val props = Properties()
            Files.newBufferedReader(file).use { props.load(it) }
            return Rules(props.stringPropertyNames().associateWith { props.getProperty(it).trim() })
        }
    }
}
