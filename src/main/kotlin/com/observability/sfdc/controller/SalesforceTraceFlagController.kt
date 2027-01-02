package com.observability.sfdc.controller

import com.observability.sfdc.domain.TraceJob
import com.observability.sfdc.dto.FrontendTraceFlagRequest
import com.observability.sfdc.dto.SalesforceCreateResponse
import com.observability.sfdc.dto.TraceFlagDto
import com.observability.sfdc.service.TraceFlagService
import com.observability.sfdc.service.impl.TraceJobService
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.validation.annotation.Validated
import org.springframework.web.bind.annotation.*

@RestController
@RequestMapping("/api/sfdc")
@Validated
@Tag(name = "Salesforce Trace Flags", description = "Endpoints for managing Salesforce TraceFlags and TraceJobs")
class SalesforceTraceFlagController(
    private val traceFlagService: TraceFlagService,
    private val traceJobService: TraceJobService
) {

    @PostMapping("/trace-flags")
    @Operation(summary = "Create Trace Flag", description = "Creates a new TraceFlag in Salesforce for a target user or class.")
    fun createTraceFlag(@Valid @RequestBody request: FrontendTraceFlagRequest): SalesforceCreateResponse {
        return traceFlagService.createTraceFlag(request) ?: SalesforceCreateResponse(id = null, success = false, errors = listOf("Failed to create TraceFlag"))
    }

    @GetMapping("/trace-flags")
    @Operation(summary = "Get Active Trace Flags", description = "Lists all currently active TraceFlags in the Salesforce organization.")
    fun getActiveTraceFlags(): List<TraceFlagDto> {
        return traceFlagService.getActiveTraceFlags()
    }

    @GetMapping("/trace-flags/all")
    @Operation(summary = "Get All Trace Flags", description = "Lists all TraceFlags (active and expired) from the Salesforce organization.")
    fun getAllTraceFlags(): List<TraceFlagDto> {
        return traceFlagService.getAllTraceFlags()
    }

    @DeleteMapping("/trace-flags/{id}")
    @Operation(summary = "Delete Trace Flag", description = "Deletes a specific TraceFlag from Salesforce.")
    fun deleteTraceFlag(@PathVariable id: String): ResponseEntity<Unit> {
        traceFlagService.deleteTraceFlag(id)
        return ResponseEntity.ok().build()
    }

    @PostMapping("/trace-jobs")
    @Operation(summary = "Create Trace Job", description = "Creates a managed trace job that automatically handles Salesforce's 24-hour limit using a sliding window.")
    fun createTraceJob(@Valid @RequestBody request: FrontendTraceFlagRequest): TraceJob {
        return traceJobService.createJob(request)
    }

    @GetMapping("/trace-jobs")
    @Operation(summary = "Get All Trace Jobs", description = "Lists all trace jobs (active, completed, cancelled) managed by the application.")
    fun getTraceJobs(@RequestParam(required = false) targetName: String?): List<TraceJob> {
        return if (!targetName.isNullOrBlank()) {
            traceJobService.searchJobsByName(targetName)
        } else {
            traceJobService.getAllJobs()
        }
    }

    @PostMapping("/trace-jobs/adopt")
    @Operation(summary = "Adopt Existing Trace Flag", description = "Imports an existing Salesforce TraceFlag as a managed trace job.")
    fun adoptTraceFlag(@Valid @RequestBody traceFlag: TraceFlagDto): TraceJob {
        return traceJobService.adoptExistingTraceFlag(traceFlag)
    }

    @DeleteMapping("/trace-jobs/{id}")
    @Operation(summary = "Cancel Trace Job", description = "Cancels a managed trace job and deletes its associated Salesforce TraceFlag.")
    fun cancelTraceJob(@PathVariable id: Long): ResponseEntity<Unit> {
        traceJobService.cancelJob(id)
        return ResponseEntity.ok().build()
    }
}
