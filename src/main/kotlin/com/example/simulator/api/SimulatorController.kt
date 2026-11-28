package com.example.simulator.api

import com.example.simulator.engine.SimulatorException
import com.example.simulator.engine.SimulatorService
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

data class StartRequest(val schema: String, val intervalMs: Long = 5000, val maxMessages: Long = 100)

data class ErrorResponse(val error: String)

@RestController
@RequestMapping("/api")
class SimulatorController(private val service: SimulatorService) {
    @GetMapping("/schemas")
    fun schemas() = service.schemas()

    @GetMapping("/schemas/{name}/preview", produces = [MediaType.APPLICATION_XML_VALUE])
    fun preview(@PathVariable name: String) = service.preview(name)

    @PostMapping("/simulations", consumes = [MediaType.APPLICATION_JSON_VALUE])
    @ResponseStatus(HttpStatus.CREATED)
    fun start(@RequestBody request: StartRequest) =
        service.start(request.schema, request.intervalMs, request.maxMessages)

    @GetMapping("/simulations")
    fun list() = service.list()

    @DeleteMapping("/simulations/{id}")
    fun stop(@PathVariable id: String) = service.stop(id)

    @ExceptionHandler(SimulatorException::class, produces = [MediaType.APPLICATION_JSON_VALUE])
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun error(e: SimulatorException) = ErrorResponse(e.message ?: "Simulator error")
}
