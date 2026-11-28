package com.example.simulator

import com.example.simulator.engine.SimulatorService
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.runApplication
import org.springframework.context.annotation.Bean
import java.nio.file.Path

@ConfigurationProperties("simulator")
data class SimulatorProperties(val xsdDir: String, val inputDir: String, val outputDir: String)

@SpringBootApplication
@EnableConfigurationProperties(SimulatorProperties::class)
class Application {
    @Bean
    fun simulatorService(p: SimulatorProperties) =
        SimulatorService(Path.of(p.xsdDir), Path.of(p.inputDir), Path.of(p.outputDir))
}

fun main(args: Array<String>) {
    runApplication<Application>(*args)
}
