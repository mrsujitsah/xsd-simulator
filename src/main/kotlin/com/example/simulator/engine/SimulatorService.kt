package com.example.simulator.engine

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class SimulationStatus(
    val id: String,
    val schema: String,
    val running: Boolean,
    val written: Long,
    val intervalMs: Long,
    val outputDir: String,
    val startedAt: String,
    val lastError: String?,
)

class SimulatorService(xsdDir: Path, inputDir: Path, outputDir: Path) : AutoCloseable {
    private val xsdDir = xsdDir.toAbsolutePath().normalize()
    private val inputDir = inputDir.toAbsolutePath().normalize()
    private val outputDir = outputDir.toAbsolutePath().normalize()
    private val executor = Executors.newScheduledThreadPool(4)
    private val simulations = ConcurrentHashMap<String, Simulation>()

    init {
        listOf(this.xsdDir, this.inputDir, this.outputDir).forEach { Files.createDirectories(it) }
    }

    /** Names of all .xsd files in the XSD directory, relative and without extension (top level only). */
    fun schemas(): List<String> = Files.list(xsdDir).use { files ->
        files.map { it.fileName.toString() }.filter { it.endsWith(".xsd") }
            .map { it.removeSuffix(".xsd") }.sorted().toList()
    }

    fun preview(schema: String): String = generator(schema).generate()

    private fun generator(schema: String): XmlGenerator {
        // Only names that are actually listed are accepted, so no path can be injected.
        if (schema !in schemas()) throw SimulatorException("Unknown schema '$schema'. Available: ${schemas()}")
        val model = XsdModel.load(xsdDir, xsdDir.resolve("$schema.xsd"))
        return XmlGenerator(model, Rules.load(inputDir.resolve("$schema.properties")))
    }

    @Synchronized
    fun start(schema: String, intervalMs: Long = 5000, maxMessages: Long = 100): SimulationStatus {
        if (intervalMs !in 100..3_600_000) throw SimulatorException("intervalMs must be 100..3600000")
        if (maxMessages !in 1..100_000) throw SimulatorException("maxMessages must be 1..100000")
        if (simulations.values.count { it.running } >= 20) throw SimulatorException("Too many running simulations")
        val generator = generator(schema)
        generator.generate() // fail now, with a clear message, rather than in the background
        val id = UUID.randomUUID().toString().substring(0, 8)
        val simulation = Simulation(id, schema, intervalMs, maxMessages, generator, outputDir.resolve(schema))
        Files.createDirectories(simulation.directory)
        simulations[id] = simulation
        simulation.task = executor.scheduleAtFixedRate(simulation::tick, 0, intervalMs, TimeUnit.MILLISECONDS)
        return simulation.status()
    }

    fun list(): List<SimulationStatus> = simulations.values.map { it.status() }.sortedBy { it.startedAt }

    fun stop(id: String): SimulationStatus {
        val simulation = simulations[id] ?: throw SimulatorException("No simulation '$id'")
        simulation.stop()
        return simulation.status()
    }

    override fun close() {
        executor.shutdownNow()
    }

    private class Simulation(
        val id: String,
        val schema: String,
        val intervalMs: Long,
        val maxMessages: Long,
        val generator: XmlGenerator,
        val directory: Path,
    ) {
        private val startedAt = Instant.now().toString()
        @Volatile var running = true
        @Volatile var written = 0L
        @Volatile var lastError: String? = null
        @Volatile var task: java.util.concurrent.Future<*>? = null

        @Synchronized
        fun tick() {
            if (!running) { task?.cancel(false); return }
            try {
                val name = "%s-%s-%06d.xml".format(schema, id, written + 1)
                // Write then rename, so readers never see half a file.
                val temp = directory.resolve("$name.tmp")
                Files.writeString(temp, generator.generate())
                Files.move(temp, directory.resolve(name), StandardCopyOption.ATOMIC_MOVE)
                written++
                lastError = null
                if (written >= maxMessages) stop()
            } catch (e: Exception) {
                lastError = e.message
            }
        }

        fun stop() {
            running = false
            task?.cancel(false)
        }

        fun status() = SimulationStatus(id, schema, running, written, intervalMs, directory.toString(), startedAt, lastError)
    }
}
