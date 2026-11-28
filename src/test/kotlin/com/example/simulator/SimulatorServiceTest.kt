package com.example.simulator

import com.example.simulator.engine.SimulatorService
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertTrue

class SimulatorServiceTest {
    @Test
    fun `sample schema produces valid XML`() {
        val out = Files.createTempDirectory("sim")
        SimulatorService(Path.of("data/xsd"), Path.of("data/input"), out).use { service ->
            // preview() validates against the XSD and throws if the XML is invalid
            repeat(50) { assertTrue(service.preview("machine").contains("MachineData")) }
        }
    }
}
