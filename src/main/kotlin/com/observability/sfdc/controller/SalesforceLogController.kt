package com.observability.sfdc.controller

import com.observability.sfdc.domain.Log
import com.observability.sfdc.dto.ApexLogDto
import com.observability.sfdc.repository.LogRepository
import com.observability.sfdc.service.ApexLogService
import com.observability.sfdc.service.impl.OrgContextService
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*

@RestController
@RequestMapping("/api/sfdc/logs")
@Tag(name = "Salesforce Logs", description = "Endpoints for managing and retrieving Salesforce debug logs")
class SalesforceLogController(
    private val apexLogService: ApexLogService,
    private val logRepository: LogRepository,
    private val orgContextService: OrgContextService
) {

    @GetMapping
    @Operation(summary = "Query Apex Logs from Salesforce", description = "Retrieves a list of Apex log headers directly from Salesforce Tooling API.")
    fun getApexLogs(
        @RequestParam(defaultValue = "10") size: Int,
        @RequestParam(defaultValue = "0") page: Int
    ): List<ApexLogDto> {
        val offset = page * size
        return apexLogService.queryApexLogs(size, offset)
    }

    @GetMapping("/db")
    @Operation(summary = "Get Logs from Database", description = "Retrieves processed logs stored in the local PostgreSQL database with optional filtering.")
    fun getDbLogs(
        @RequestParam(required = false) className: String?,
        @RequestParam(required = false) author: String?,
        @RequestParam(defaultValue = "10") size: Int,
        @RequestParam(defaultValue = "0") page: Int
    ): List<Log> {
        val pageable = PageRequest.of(page, size, Sort.by("requestTime").descending())
        val orgId = orgContextService.getActiveOrgId()
        return when {
            !className.isNullOrBlank() && !author.isNullOrBlank() ->
                logRepository.findByOrgIdAndApexClassNameContainingIgnoreCaseAndAuthorNameContainingIgnoreCase(orgId, className, author, pageable)
            !className.isNullOrBlank() ->
                logRepository.findByOrgIdAndApexClassNameContainingIgnoreCase(orgId, className, pageable)
            !author.isNullOrBlank() ->
                logRepository.findByOrgIdAndAuthorNameContainingIgnoreCase(orgId, author, pageable)
            else -> logRepository.findAllByOrgIdOrderByRequestTimeDesc(orgId, pageable)
        }
    }

    @GetMapping("/{id}/body")
    @Operation(summary = "Get Log Body", description = "Fetches the full text body of a specific Apex log, checking local storage first.")
    fun getLogBody(@PathVariable id: String): String {
        return apexLogService.getLogBody(id) ?: ""
    }

    @GetMapping("/{id}/download")
    @Operation(summary = "Download Log File", description = "Downloads the compressed (.gz) log file from storage.")
    fun downloadLog(
        @PathVariable id: String,
        @RequestParam(required = false) operation: String?
    ): ResponseEntity<org.springframework.core.io.Resource> {
        val stream = apexLogService.getLogDownloadStream(id)
            ?: throw com.observability.sfdc.exception.ResourceNotFoundException("Log not available for download", "Log", id)
        val downloadName = "${operation ?: "log"}_$id.log.gz"
        val resource = org.springframework.core.io.InputStreamResource(stream)
        return ResponseEntity.ok()
            .contentType(org.springframework.http.MediaType.parseMediaType("application/gzip"))
            .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"$downloadName\"")
            .body(resource)
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "Delete Log", description = "Deletes a specific Apex log from Salesforce and local storage.")
    fun deleteLog(@PathVariable id: String): ResponseEntity<Unit> {
        apexLogService.deleteLog(id)
        return ResponseEntity.ok().build()
    }

    @DeleteMapping
    @Operation(summary = "Bulk Delete Logs", description = "Deletes multiple logs by ID or deletes all logs if no IDs are provided.")
    fun deleteLogs(@RequestParam(required = false) ids: List<String>?): ResponseEntity<Map<String, Any>> {
        return if (ids.isNullOrEmpty()) {
            val count = apexLogService.deleteAllLogs()
            ResponseEntity.ok(mapOf("message" to "Successfully deleted $count logs from Salesforce", "count" to count))
        } else {
            val results = apexLogService.deleteLogs(ids)
            ResponseEntity.ok(mapOf("results" to results))
        }
    }
}
