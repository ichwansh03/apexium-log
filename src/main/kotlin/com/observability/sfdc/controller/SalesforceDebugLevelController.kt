package com.observability.sfdc.controller

import com.observability.sfdc.domain.DebugLevel
import com.observability.sfdc.dto.DebugLevelDto
import com.observability.sfdc.service.DebugLevelMetadataService
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.validation.annotation.Validated
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/sfdc/debug-levels")
@Validated
@Tag(name = "Salesforce Debug Levels", description = "Endpoints for retrieving Salesforce debug configurations")
class SalesforceDebugLevelController(
    private val debugLevelMetadataService: DebugLevelMetadataService
) {

    @GetMapping
    @Operation(summary = "Get Debug Levels from Salesforce", description = "Retrieves all available debug configurations directly from Salesforce.")
    fun getDebugLevels(
        @RequestParam(defaultValue = "10") size: Int,
        @RequestParam(defaultValue = "0") page: Int
    ): List<DebugLevelDto> {
        val offset = page * size
        return debugLevelMetadataService.getAllDebugLevels(limit = size, offset = offset)
    }

    @GetMapping("/db")
    @Operation(summary = "Search Debug Levels in Database", description = "Searches for debug levels stored in the local database.")
    fun searchDebugLevels(
        @RequestParam(required = false) name: String?,
        @RequestParam(defaultValue = "10") size: Int,
        @RequestParam(defaultValue = "0") page: Int
    ): List<DebugLevel> {
        val offset = page * size
        return debugLevelMetadataService.searchDebugLevels(name, size, offset)
    }
}
