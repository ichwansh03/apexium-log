package com.observability.sfdc.service.impl

import com.observability.sfdc.domain.ApexClass
import com.observability.sfdc.domain.ApexPage
import com.observability.sfdc.domain.ApexTrigger
import com.observability.sfdc.domain.DebugLevel
import com.observability.sfdc.domain.Report
import com.observability.sfdc.dto.*
import com.observability.sfdc.exception.ResourceNotFoundException
import com.observability.sfdc.exception.ValidationException
import com.observability.sfdc.repository.ApexClassRepository
import com.observability.sfdc.repository.ApexPageRepository
import com.observability.sfdc.repository.ApexTriggerRepository
import com.observability.sfdc.repository.DebugLevelRepository
import com.observability.sfdc.repository.ReportRepository
import com.observability.sfdc.service.ApexClassMetadataService
import com.observability.sfdc.service.ApexPageMetadataService
import com.observability.sfdc.service.ApexTriggerMetadataService
import com.observability.sfdc.service.DebugLevelMetadataService
import com.observability.sfdc.service.MetadataCaptureService
import com.observability.sfdc.service.MetadataDetailService
import com.observability.sfdc.service.impl.OrgContextService
import com.observability.sfdc.service.ReportMetadataService
import com.observability.sfdc.util.ReportToSoqlConverter
import com.observability.sfdc.service.SalesforceBaseService
import org.springframework.beans.factory.annotation.Value
import org.springframework.cache.annotation.Cacheable
import org.springframework.core.ParameterizedTypeReference
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.http.HttpEntity
import org.springframework.http.HttpMethod
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

@Service
class SalesforceMetadataService(
    authService: SalesforceAuthService,
    private val classRepository: ApexClassRepository,
    private val triggerRepository: ApexTriggerRepository,
    private val apexPageRepository: ApexPageRepository,
    private val debugLevelRepository: DebugLevelRepository,
    private val metadataRevisionStore: MetadataRevisionStore,
    private val reportRepository: ReportRepository,
    private val reportToSoqlConverter: ReportToSoqlConverter,
    private val orgContextService: OrgContextService,
    private val syncStatusService: MetadataSyncStatusService,
    transactionManager: PlatformTransactionManager,
    private val jdbcTemplate: JdbcTemplate,
    @Value($$"${salesforce.api-version}") apiVersion: String
    ) : SalesforceBaseService(authService, apiVersion), ApexClassMetadataService, ApexTriggerMetadataService, ApexPageMetadataService, DebugLevelMetadataService, ReportMetadataService, MetadataDetailService, MetadataCaptureService {

    private val salesforceIdPattern = Regex("^[a-zA-Z0-9]{15}(?:[a-zA-Z0-9]{3})?$")
    private val sfdcDateFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME
    private val transactionTemplate = TransactionTemplate(transactionManager)
    private val activeCaptureOrgs = ConcurrentHashMap.newKeySet<String>()

    private fun currentOrgId(): String = orgContextService.getActiveOrgId()

    private fun parseSfdcDate(dateStr: String?): Instant? {
        if (dateStr.isNullOrBlank()) return null
        return try {
            OffsetDateTime.parse(dateStr, sfdcDateFormatter).toInstant()
        } catch (e: Exception) {
            logger.warn("Failed to parse Salesforce date: $dateStr")
            null
        }
    }

    private fun buildClassWhereClause(): String {
        return "WHERE Status = 'Active' " +
            "AND (NOT Name LIKE '%Test') AND (NOT Name LIKE 'Test%') " +
            "AND (NOT Name LIKE '%Tests') AND (NOT Name LIKE '%Mock') AND (NOT Name LIKE '%Factory') "
    }

    private fun buildTriggerWhereClause(): String {
        return "WHERE Status = 'Active' "
    }

    private data class MetadataTypeDescriptor(
        val entityType: String,
        val objectName: String,
        val bodyColumn: String,
        val baseWhereClause: String,
        val extraSelect: String
    )

    private fun metadataDescriptors(): List<MetadataTypeDescriptor> = listOf(
        MetadataTypeDescriptor(
            entityType = "ApexClass",
            objectName = "ApexClass",
            bodyColumn = "Body",
            baseWhereClause = buildClassWhereClause(),
            extraSelect = ", Status, LengthWithoutComments, CreatedDate, CreatedBy.Name"
        ),
        MetadataTypeDescriptor(
            entityType = "ApexTrigger",
            objectName = "ApexTrigger",
            bodyColumn = "Body",
            baseWhereClause = buildTriggerWhereClause(),
            extraSelect = ", Status, TableEnumOrId, UsageBeforeInsert, UsageBeforeUpdate, UsageBeforeDelete, " +
                "UsageAfterInsert, UsageAfterUpdate, UsageAfterDelete, UsageAfterUndelete, CreatedDate, CreatedBy.Name"
        ),
        MetadataTypeDescriptor(
            entityType = "ApexPage",
            objectName = "ApexPage",
            bodyColumn = "Markup",
            baseWhereClause = "",
            extraSelect = ", CreatedDate, CreatedBy.Name"
        )
    )

    override fun countApexClassesFromSalesforce(): Int =
        countSalesforceRecords("ApexClass", buildClassWhereClause())

    override fun countApexTriggersFromSalesforce(): Int =
        countSalesforceRecords("ApexTrigger", buildTriggerWhereClause())

    override fun countApexPagesFromSalesforce(): Int =
        countSalesforceRecords("ApexPage", "")

    private fun countSalesforceRecords(objectType: String, whereClause: String): Int {
        val query = "SELECT COUNT() FROM $objectType $whereClause"
        return executeWithToken("counting $objectType", 0) { token, instanceUrl ->
            val uri = buildUri(instanceUrl, "query").queryParam("q", query).build().toUri()
            val entity = HttpEntity<Unit>(createHeaders(token))
            val response = restTemplate.exchange(uri, HttpMethod.GET, entity, object : ParameterizedTypeReference<SalesforceQueryResult<Map<String, Any>>>() {})
            response.body?.totalSize ?: 0
        }
    }

    @Cacheable(
        value = ["sf_metadata"],
        key = "@orgContextService.getActiveOrgId() + ':debug_levels:' + (#name ?: 'all') + ':' + #limit + ':' + #offset",
        unless = "#result == null"
    )
    override fun getAllDebugLevels(name: String?, limit: Int, offset: Int): List<DebugLevelDto> {
        var query = "SELECT Id, DeveloperName, MasterLabel, ApexCode, ApexProfiling, Callout, Database, System, Validation, Visualforce, Workflow FROM DebugLevel "
        if (!name.isNullOrBlank()) {
            val escapedName = name.replace("'", "\\'")
            query += "WHERE DeveloperName LIKE '%$escapedName%' OR MasterLabel LIKE '%$escapedName%' "
        }
        query += "LIMIT $limit OFFSET $offset"
        
        val records = querySalesforce("querying DebugLevels", query, object : ParameterizedTypeReference<SalesforceQueryResult<DebugLevelDto>>() {})
        if (records.isNotEmpty()) syncDebugLevelsToDatabase(records)
        return records
    }

    override fun fetchApexClassesFromSalesforce(name: String?, limit: Int, offset: Int): List<ApexClassDto> {
        var query = "SELECT Id, Name, ApiVersion, Status, LengthWithoutComments, LastModifiedDate, LastModifiedBy.Name, CreatedDate, CreatedBy.Name, Body FROM ApexClass ${buildClassWhereClause()}"
        if (!name.isNullOrBlank()) {
            val escapedName = name.replace("'", "\\'")
            query += "AND Name LIKE '%$escapedName%' "
        }
        
        query += "ORDER BY Name ASC LIMIT $limit OFFSET $offset"
        
        val records = querySalesforce("querying ApexClasses", query, object : ParameterizedTypeReference<SalesforceQueryResult<ApexClassDto>>() {})
        if (records.isNotEmpty()) {
            val coverageMap = fetchCoverageForMetadata(records.map { it.id })
            return records.map { it.copy(coverage = coverageMap[it.id]) }
        }
        return records
    }

    override fun fetchApexTriggersFromSalesforce(name: String?, limit: Int, offset: Int): List<ApexTriggerDto> {
        var query = "SELECT Id, Name, TableEnumOrId, ApiVersion, Status, UsageBeforeInsert, UsageBeforeUpdate, UsageBeforeDelete, UsageAfterInsert, UsageAfterUpdate, UsageAfterDelete, UsageAfterUndelete, LastModifiedDate, LastModifiedBy.Name, CreatedDate, CreatedBy.Name, Body FROM ApexTrigger ${buildTriggerWhereClause()}"
        if (!name.isNullOrBlank()) {
            val escapedName = name.replace("'", "\\'")
            query += "AND Name LIKE '%$escapedName%' "
        }
        query += "ORDER BY Name ASC LIMIT $limit OFFSET $offset"
        
        val records = querySalesforce("querying ApexTriggers", query, object : ParameterizedTypeReference<SalesforceQueryResult<ApexTriggerDto>>() {})
        if (records.isNotEmpty()) {
            val coverageMap = fetchCoverageForMetadata(records.map { it.id })
            return records.map { it.copy(coverage = coverageMap[it.id]) }
        }
        return records
    }

    @Cacheable(
        value = ["sf_metadata"],
        key = "@orgContextService.getActiveOrgId() + ':apex_classes:' + (#name ?: 'all') + ':' + #limit + ':' + #offset",
        unless = "#result == null"
    )
    override fun getAllApexClasses(name: String?, limit: Int, offset: Int): List<ApexClassDto> = fetchApexClassesFromSalesforce(name, limit, offset)

    @Cacheable(
        value = ["sf_metadata"],
        key = "@orgContextService.getActiveOrgId() + ':apex_triggers:' + (#name ?: 'all') + ':' + #limit + ':' + #offset",
        unless = "#result == null"
    )
    override fun getAllApexTriggers(name: String?, limit: Int, offset: Int): List<ApexTriggerDto> = fetchApexTriggersFromSalesforce(name, limit, offset)

    override fun fetchApexPagesFromSalesforce(name: String?, limit: Int, offset: Int): List<ApexPageDto> {
        var query = "SELECT Id, Name, ApiVersion, LastModifiedDate, LastModifiedBy.Name, CreatedDate, CreatedBy.Name, Markup FROM ApexPage"
        if (!name.isNullOrBlank()) {
            val escapedName = name.replace("'", "\\'")
            query += " WHERE Name LIKE '%$escapedName%'"
        }
        query += " ORDER BY Name ASC LIMIT $limit OFFSET $offset"

        return querySalesforce("querying ApexPages", query, object : ParameterizedTypeReference<SalesforceQueryResult<ApexPageDto>>() {})
    }

    @Cacheable(
        value = ["sf_metadata"],
        key = "@orgContextService.getActiveOrgId() + ':apex_pages:' + (#name ?: 'all') + ':' + #limit + ':' + #offset",
        unless = "#result == null"
    )
    override fun getAllApexPages(name: String?, limit: Int, offset: Int): List<ApexPageDto> =
        fetchApexPagesFromSalesforce(name, limit, offset)

    @Cacheable(
        value = ["sf_metadata"],
        key = "@orgContextService.getActiveOrgId() + ':reports:' + (#name ?: 'all') + ':' + #limit + ':' + #offset",
        unless = "#result == null"
    )
    override fun getAllReports(name: String?, limit: Int, offset: Int): List<ReportDto> {
        var query = "SELECT Id, Name, DeveloperName, FolderName, CreatedDate, CreatedBy.Name, LastModifiedDate, LastModifiedBy.Name FROM Report "
        if (!name.isNullOrBlank()) {
            val escapedName = name.replace("'", "\\'")
            query += "WHERE Name LIKE '%$escapedName%' OR DeveloperName LIKE '%$escapedName%' "
        }
        query += "ORDER BY Name ASC LIMIT $limit OFFSET $offset"

        val records = querySalesforce("querying Reports", query, object : ParameterizedTypeReference<SalesforceQueryResult<ReportDto>>() {}, useTooling = false)
        if (records.isNotEmpty()) syncReportsToDatabase(records)
        return records
    }

    @Cacheable(
        value = ["sf_metadata"],
        key = "@orgContextService.getActiveOrgId() + ':report_describe:' + #reportId",
        unless = "#result == null"
    )
    override fun getReportDescribe(reportId: String): ReportDescribeDto? {
        val safeId = reportId.trim().replace("'", "\\'")
        return executeWithToken("fetching report describe for $safeId", null) { token, instanceUrl ->
            val uri = "$instanceUrl/services/data/$apiVersion/analytics/reports/$safeId/describe"
            val entity = HttpEntity<Unit>(createHeaders(token))
            val response = restTemplate.exchange(uri, HttpMethod.GET, entity, ReportDescribeDto::class.java)
            response.body
        }
    }

    override fun convertReportToSoql(reportId: String): ReportSoqlDto? {
        val describe = getReportDescribe(reportId) ?: return null
        val instanceUrl = authService.getAccessToken()?.instanceUrl
        return reportToSoqlConverter.convert(reportId, describe, instanceUrl)
    }


    private fun fetchCoverageForMetadata(ids: List<String>): Map<String, ApexCodeCoverageDto> {
        if (ids.isEmpty()) return emptyMap()
        return ids.chunked(200).flatMap { chunk ->
            val idList = chunk.joinToString(",") { "'$it'" }
            val query = "SELECT ApexClassOrTriggerId, NumLinesCovered, NumLinesUncovered FROM ApexCodeCoverageAggregate WHERE ApexClassOrTriggerId IN ($idList)"
            querySalesforce("querying coverage", query, object : ParameterizedTypeReference<SalesforceQueryResult<ApexCodeCoverageDto>>() {})
        }.associateBy { it.apexClassOrTriggerId }
    }

    // --- Search methods ---
    override fun searchClasses(name: String?, limit: Int, offset: Int): List<ApexClass> {
        val pageable = PageRequest.of(offset / limit, limit, Sort.by("name").ascending())
        val orgId = currentOrgId()
        return if (name.isNullOrBlank()) classRepository.findAllByOrgId(orgId, pageable)
        else classRepository.findByOrgIdAndNameContainingIgnoreCase(orgId, name, pageable)
    }

    override fun searchTriggers(name: String?, limit: Int, offset: Int): List<ApexTrigger> {
        val pageable = PageRequest.of(offset / limit, limit, Sort.by("name").ascending())
        val orgId = currentOrgId()
        return if (name.isNullOrBlank()) triggerRepository.findAllByOrgId(orgId, pageable)
        else triggerRepository.findByOrgIdAndNameContainingIgnoreCaseOrSobjectContainingIgnoreCase(orgId, name, pageable)
    }

    override fun searchApexPages(name: String?, limit: Int, offset: Int): List<ApexPage> {
        val pageable = PageRequest.of(offset / limit, limit, Sort.by("name").ascending())
        val orgId = currentOrgId()
        return if (name.isNullOrBlank()) apexPageRepository.findAllByOrgId(orgId, pageable)
        else apexPageRepository.findByOrgIdAndNameContainingIgnoreCase(orgId, name, pageable)
    }

    override fun searchDebugLevels(name: String?, limit: Int, offset: Int): List<DebugLevel> {
        val pageable = PageRequest.of(offset / limit, limit, Sort.by("developerName").ascending())
        val orgId = currentOrgId()
        if (!name.isNullOrBlank()) getAllDebugLevels(name, 200, 0) else if (debugLevelRepository.countByOrgId(orgId) == 0L) getAllDebugLevels(null, 200, 0)
        return if (name.isNullOrBlank()) debugLevelRepository.findAllByOrgId(orgId, pageable) else debugLevelRepository.findByOrgIdAndDeveloperNameContainingIgnoreCaseOrMasterLabelContainingIgnoreCase(orgId, name, pageable)
    }

    override fun searchReports(name: String?, limit: Int, offset: Int): List<Report> {
        val pageable = PageRequest.of(offset / limit, limit, Sort.by("name").ascending())
        val orgId = currentOrgId()
        if (!name.isNullOrBlank()) {
            val dtos = getAllReports(name, 200, 0)
            syncReportsToDatabase(dtos)
        } else if (reportRepository.countByOrgId(orgId) == 0L) {
            val dtos = getAllReports(null, 200, 0)
            syncReportsToDatabase(dtos)
        }
        return if (name.isNullOrBlank()) reportRepository.findAllByOrgId(orgId, pageable) else reportRepository.findByOrgIdAndNameContainingIgnoreCaseOrDeveloperNameContainingIgnoreCase(orgId, name, pageable)
    }

    // --- Detail & Related ---
    override fun getMetadataDetail(id: String, type: String): MetadataDetailDto? {
        val objectType = if (type == "ApexClass" || type == "ApexTrigger") type else throw ValidationException("Invalid metadata type: $type. Must be 'ApexClass' or 'ApexTrigger'", "type")
        if (!salesforceIdPattern.matches(id)) throw ValidationException("Invalid Salesforce ID: $id", "id")
        val fields = if (objectType == "ApexTrigger") "Id, Name, TableEnumOrId, ApiVersion, Status, UsageBeforeInsert, UsageBeforeUpdate, UsageBeforeDelete, UsageAfterInsert, UsageAfterUpdate, UsageAfterDelete, UsageAfterUndelete, LastModifiedDate, LastModifiedBy.Name, Body"
                     else "Id, Name, ApiVersion, Status, LastModifiedDate, LastModifiedBy.Name, Body"
        
        val safeId = id.trim().replace("'", "\\'")
        val query = "SELECT $fields FROM $objectType WHERE Id = '$safeId'"
        return executeWithToken("fetching metadata detail for $id", null) { token, instanceUrl ->
            val uri = buildUri(instanceUrl, "query").queryParam("q", query).build().toUri()
            val coverage = fetchCoverageForMetadata(listOf(safeId))[safeId]
            
            if (objectType == "ApexTrigger") {
                val trigger = restTemplate.exchange(uri, HttpMethod.GET, HttpEntity<Unit>(createHeaders(token)), object : ParameterizedTypeReference<SalesforceQueryResult<ApexTriggerDto>>() {}).body?.records?.firstOrNull() ?: return@executeWithToken null
                MetadataDetailDto(trigger.id, trigger.name!!, "ApexTrigger", trigger.apiVersion, trigger.status, trigger.lastModifiedDate, trigger.lastModifiedBy?.name, trigger.tableEnumOrId, mapTriggerEvents(trigger), findRelatedTestClasses(
                    trigger.name
                ), coverage, body = trigger.body)
            } else {
                val apexClass = restTemplate.exchange(uri, HttpMethod.GET, HttpEntity<Unit>(createHeaders(token)), object : ParameterizedTypeReference<SalesforceQueryResult<ApexClassDto>>() {}).body?.records?.firstOrNull() ?: return@executeWithToken null
                MetadataDetailDto(apexClass.id, apexClass.name!!, "ApexClass", apexClass.apiVersion, apexClass.status, apexClass.lastModifiedDate, apexClass.lastModifiedBy?.name, testClasses = findRelatedTestClasses(
                    apexClass.name
                ), coverage = coverage, body = apexClass.body)
            }
        }
    }

    internal open fun findRelatedTestClasses(name: String): List<ApexClassDto> {
        return executeWithToken("searching related test classes for $name", emptyList()) { token, instanceUrl ->
            val safeName = name.replace("'", "\\'")
            val sosl = "FIND {$safeName AND \"@isTest\"} IN ALL FIELDS RETURNING ApexClass (Id, Name, ApiVersion, Status, LastModifiedDate, LastModifiedBy.Name WHERE Name != '$safeName' AND Status = 'Active')"
            val uri = buildUri(instanceUrl, "search").queryParam("q", sosl).build().toUri()
            restTemplate.exchange(uri, HttpMethod.GET, HttpEntity<Unit>(createHeaders(token)), object : ParameterizedTypeReference<SalesforceSearchResponse<ApexClassDto>>() {}).body?.searchRecords ?: emptyList()
        }
    }

    // --- Sync Methods ---
    override fun syncDebugLevelsToDatabase(dtos: List<DebugLevelDto>) {
        val orgId = currentOrgId()
        dtos.distinctBy { it.id }.forEach { dto ->
            try {
                transactionTemplate.executeWithoutResult {
                    acquireLock("listing:DebugLevel:$orgId:${dto.id}")
                    val entity = debugLevelRepository.findByOrgIdAndSfdcId(orgId, dto.id).orElse(DebugLevel(orgId = orgId, sfdcId = dto.id, developerName = dto.developerName, masterLabel = dto.masterLabel, apexCode = dto.apexCode, apexProfiling = dto.apexProfiling, callout = dto.callout, database = dto.database, system = dto.system, validation = dto.validation, visualforce = dto.visualforce, workflow = dto.workflow))
                    debugLevelRepository.save(entity.copy(developerName = dto.developerName, masterLabel = dto.masterLabel, apexCode = dto.apexCode, apexProfiling = dto.apexProfiling, callout = dto.callout, database = dto.database, system = dto.system, validation = dto.validation, visualforce = dto.visualforce, workflow = dto.workflow))
                }
            } catch (e: Exception) {
                logger.error("Failed to sync DebugLevel ${dto.id}: ${e.message}", e)
            }
        }
    }

    override fun syncClassesToDatabase(dtos: List<ApexClassDto>) {
        val orgId = currentOrgId()
        dtos.distinctBy { it.id }.forEach { dto ->
            try {
                transactionTemplate.executeWithoutResult {
                    syncMetadataBody(
                        entityType = "ApexClass",
                        sfdcId = dto.id,
                        apiName = dto.name,
                        orgId = orgId,
                        body = dto.body,
                        apiVersion = dto.apiVersion,
                        lastModifiedDate = dto.lastModifiedDate,
                        lastModifiedByName = dto.lastModifiedBy?.name,
                        source = "sync"
                    )
                    acquireLock("listing:ApexClass:$orgId:${dto.id}")
                    val entity = classRepository.findByOrgIdAndSfdcId(orgId, dto.id).orElse(ApexClass(orgId = orgId, sfdcId = dto.id, name = dto.name, apiVersion = dto.apiVersion, status = dto.status, lengthWithoutComments = dto.lengthWithoutComments, lastModifiedDate = dto.lastModifiedDate, lastModifiedByName = dto.lastModifiedBy?.name, createdDate = dto.createdDate, createdByName = dto.createdBy?.name, numLinesCovered = dto.coverage?.numLinesCovered, numLinesUncovered = dto.coverage?.numLinesUncovered))
                    classRepository.save(entity.copy(name = dto.name, apiVersion = dto.apiVersion, status = dto.status, lengthWithoutComments = dto.lengthWithoutComments, lastModifiedDate = dto.lastModifiedDate, lastModifiedByName = dto.lastModifiedBy?.name, createdDate = dto.createdDate, createdByName = dto.createdBy?.name, numLinesCovered = dto.coverage?.numLinesCovered, numLinesUncovered = dto.coverage?.numLinesUncovered))
                }
            } catch (e: Exception) {
                logger.error("Failed to sync ApexClass ${dto.id}: ${e.message}", e)
            }
        }
    }

    override fun syncTriggersToDatabase(dtos: List<ApexTriggerDto>) {
        val orgId = currentOrgId()
        dtos.distinctBy { it.id }.forEach { dto ->
            try {
                transactionTemplate.executeWithoutResult {
                    syncMetadataBody(
                        entityType = "ApexTrigger",
                        sfdcId = dto.id,
                        apiName = dto.name,
                        orgId = orgId,
                        body = dto.body,
                        apiVersion = dto.apiVersion,
                        lastModifiedDate = dto.lastModifiedDate,
                        lastModifiedByName = dto.lastModifiedBy?.name,
                        source = "sync"
                    )
                    acquireLock("listing:ApexTrigger:$orgId:${dto.id}")
                    val entity = triggerRepository.findByOrgIdAndSfdcId(orgId, dto.id).orElse(ApexTrigger(orgId = orgId, sfdcId = dto.id, name = dto.name, sobject = dto.tableEnumOrId, apiVersion = dto.apiVersion, status = dto.status, usageBeforeInsert = dto.usageBeforeInsert, usageBeforeUpdate = dto.usageBeforeUpdate, usageBeforeDelete = dto.usageBeforeDelete, usageAfterInsert = dto.usageAfterInsert, usageAfterUpdate = dto.usageAfterUpdate, usageAfterDelete = dto.usageAfterDelete, usageAfterUndelete = dto.usageAfterUndelete, lastModifiedDate = dto.lastModifiedDate, lastModifiedByName = dto.lastModifiedBy?.name, createdDate = dto.createdDate, createdByName = dto.createdBy?.name, numLinesCovered = dto.coverage?.numLinesCovered, numLinesUncovered = dto.coverage?.numLinesUncovered))
                    triggerRepository.save(entity.copy(name = dto.name, sobject = dto.tableEnumOrId, apiVersion = dto.apiVersion, status = dto.status, usageBeforeInsert = dto.usageBeforeInsert, usageBeforeUpdate = dto.usageBeforeUpdate, usageBeforeDelete = dto.usageBeforeDelete, usageAfterInsert = dto.usageAfterInsert, usageAfterUpdate = dto.usageAfterUpdate, usageAfterDelete = dto.usageAfterDelete, usageAfterUndelete = dto.usageAfterUndelete, lastModifiedDate = dto.lastModifiedDate, lastModifiedByName = dto.lastModifiedBy?.name, createdDate = dto.createdDate, createdByName = dto.createdBy?.name, numLinesCovered = dto.coverage?.numLinesCovered, numLinesUncovered = dto.coverage?.numLinesUncovered))
                }
            } catch (e: Exception) {
                logger.error("Failed to sync ApexTrigger ${dto.id}: ${e.message}", e)
            }
        }
    }

    override fun syncApexPagesToDatabase(dtos: List<ApexPageDto>) {
        val orgId = currentOrgId()
        dtos.distinctBy { it.id }.forEach { dto ->
            try {
                transactionTemplate.executeWithoutResult {
                    syncMetadataBody(
                        entityType = "ApexPage",
                        sfdcId = dto.id,
                        apiName = dto.name,
                        orgId = orgId,
                        body = dto.markup,
                        apiVersion = dto.apiVersion,
                        lastModifiedDate = dto.lastModifiedDate,
                        lastModifiedByName = dto.lastModifiedBy?.name,
                        source = "sync"
                    )
                    acquireLock("listing:ApexPage:$orgId:${dto.id}")
                    val entity = apexPageRepository.findByOrgIdAndSfdcId(orgId, dto.id).orElse(
                        ApexPage(
                            orgId = orgId,
                            sfdcId = dto.id,
                            name = dto.name,
                            apiVersion = dto.apiVersion,
                            lastModifiedDate = dto.lastModifiedDate,
                            lastModifiedByName = dto.lastModifiedBy?.name,
                            createdDate = dto.createdDate,
                            createdByName = dto.createdBy?.name
                        )
                    )
                    apexPageRepository.save(
                        entity.copy(
                            name = dto.name,
                            apiVersion = dto.apiVersion,
                            lastModifiedDate = dto.lastModifiedDate,
                            lastModifiedByName = dto.lastModifiedBy?.name,
                            createdDate = dto.createdDate,
                            createdByName = dto.createdBy?.name
                        )
                    )
                }
            } catch (e: Exception) {
                logger.error("Failed to sync ApexPage ${dto.id}: ${e.message}", e)
            }
        }
    }

    override fun syncReportsToDatabase(dtos: List<ReportDto>) {
        val orgId = currentOrgId()
        dtos.distinctBy { it.id }.forEach { dto ->
            try {
                transactionTemplate.executeWithoutResult {
                    acquireLock("listing:Report:$orgId:${dto.id}")
                    val entity = reportRepository.findByOrgIdAndSfdcId(orgId, dto.id).orElse(Report(orgId = orgId, sfdcId = dto.id, name = dto.name, developerName = dto.developerName, folderName = dto.folderName, createdDate = dto.createdDate, createdByName = dto.createdBy?.name, lastModifiedDate = dto.lastModifiedDate, lastModifiedByName = dto.lastModifiedBy?.name))
                    reportRepository.save(entity.copy(name = dto.name, developerName = dto.developerName, folderName = dto.folderName, createdDate = dto.createdDate, createdByName = dto.createdBy?.name, lastModifiedDate = dto.lastModifiedDate, lastModifiedByName = dto.lastModifiedBy?.name))
                }
            } catch (e: Exception) {
                logger.error("Failed to sync Report ${dto.id}: ${e.message}", e)
            }
        }
    }

    // --- Incremental metadata capture ---

    override fun captureIncrementalChanges(batchSize: Int): Map<String, Int> {
        authService.getAccessToken()
            ?: throw IllegalStateException("Salesforce authentication unavailable for metadata capture")
        val orgId = currentOrgId()
        val epoch = orgContextService.currentEpoch()
        if (!activeCaptureOrgs.add(orgId)) {
            logger.info("Metadata capture already running for org $orgId; skipping overlapping cycle")
            return emptyMap()
        }
        return try {
            val results = mutableMapOf<String, Int>()
            metadataDescriptors().forEach { descriptor ->
                if (!orgContextService.isCurrentOrg(orgId, epoch)) {
                    logger.warn("Org changed before capturing ${descriptor.entityType}; aborting cycle")
                    return@forEach
                }
                val existingWatermark = metadataRevisionStore.getWatermark(orgId, descriptor.entityType)
                val source = if (existingWatermark == null) "baseline" else "poll"
                syncStatusService.markRunning(orgId, descriptor.entityType, source)
                results[descriptor.entityType] = try {
                    captureType(orgId, epoch, descriptor, batchSize, existingWatermark, source)
                } catch (e: Exception) {
                    logger.error("Failed to capture ${descriptor.entityType} changes: ${e.message}", e)
                    syncStatusService.markFailed(orgId, descriptor.entityType, e.message ?: "Unknown error")
                    -1
                }
            }
            results
        } finally {
            activeCaptureOrgs.remove(orgId)
        }
    }

    private fun captureType(
        orgId: String,
        epoch: Long,
        descriptor: MetadataTypeDescriptor,
        batchSize: Int,
        existingWatermark: Instant?,
        source: String
    ): Int {
        val since = existingWatermark?.minusSeconds(WATERMARK_OVERLAP_SECONDS)
        val fields = "Id, Name, ApiVersion, LastModifiedDate, LastModifiedBy.Name, SystemModstamp" +
            descriptor.extraSelect + ", ${descriptor.bodyColumn}"
        val whereClause = whereClauseWithWatermark(descriptor.baseWhereClause, since)
        val query = "SELECT $fields FROM ${descriptor.objectName} $whereClause ORDER BY SystemModstamp ASC, Id ASC"

        var processed = 0
        var changed = 0
        var failed = 0
        var aborted = false
        var maxStamp: Instant? = null

        streamSalesforcePages(
            operationName = "querying ${descriptor.objectName} changes",
            query = query,
            typeReference = object : ParameterizedTypeReference<SalesforceQueryResult<MetadataChangeDto>>() {},
            expectedOrgId = orgId,
            useTooling = true,
            batchSize = batchSize,
            shouldContinue = {
                val current = orgContextService.isCurrentOrg(orgId, epoch)
                if (!current) {
                    aborted = true
                    logger.warn("Org changed while streaming ${descriptor.entityType}; aborting without watermark update")
                }
                current
            },
            onPage = page@{ records ->
                if (aborted || !orgContextService.isCurrentOrg(orgId, epoch)) {
                    aborted = true
                    return@page
                }
                val coverageMap = if (descriptor.entityType == "ApexClass" || descriptor.entityType == "ApexTrigger") {
                    fetchCoverageForMetadata(records.map { it.id })
                } else {
                    emptyMap()
                }
                records.forEach { record ->
                    if (aborted || !orgContextService.isCurrentOrg(orgId, epoch)) {
                        aborted = true
                        return@forEach
                    }
                    processed++
                    try {
                        val content = record.content()
                        val revision = transactionTemplate.execute {
                            val rev = if (content != null) {
                                metadataRevisionStore.recordSnapshot(
                                    orgId = orgId,
                                    entityType = descriptor.entityType,
                                    sfdcId = record.id,
                                    apiName = record.name,
                                    body = content,
                                    apiVersion = record.apiVersion,
                                    changedAt = parseSfdcDate(record.lastModifiedDate ?: record.systemModstamp),
                                    changedByName = record.lastModifiedBy?.name,
                                    source = source
                                )
                            } else {
                                null
                            }
                            upsertListingEntity(orgId, descriptor.entityType, record, coverageMap[record.id])
                            rev
                        }
                        if (revision != null) changed++
                    } catch (e: Exception) {
                        failed++
                        logger.error("Failed to store ${descriptor.entityType} ${record.id}: ${e.message}", e)
                    }
                    val stamp = parseSfdcDate(record.systemModstamp ?: record.lastModifiedDate)
                    if (stamp != null && (maxStamp == null || stamp.isAfter(maxStamp))) {
                        maxStamp = stamp
                    }
                }
                syncStatusService.updateProgress(orgId, descriptor.entityType, processed, changed, failed)
            }
        )

        if (aborted) {
            syncStatusService.markFailed(orgId, descriptor.entityType, "Org switched during capture", processed, changed)
            return changed
        }
        if (failed > 0) {
            syncStatusService.markCompleted(orgId, descriptor.entityType, processed, changed, failed, source)
            logger.warn("Captured ${descriptor.entityType} for org $orgId with failures: processed=$processed, changed=$changed, failed=$failed; watermark not advanced")
            return changed
        }

        val newWatermark = maxStamp ?: existingWatermark ?: Instant.now()
        if (existingWatermark == null || newWatermark.isAfter(existingWatermark)) {
            metadataRevisionStore.saveWatermark(orgId, descriptor.entityType, newWatermark)
        }
        syncStatusService.markCompleted(orgId, descriptor.entityType, processed, changed, source = source)
        logger.info("Captured ${descriptor.entityType} changes for org $orgId: processed=$processed, changed=$changed, source=$source")
        return changed
    }

    private fun whereClauseWithWatermark(baseWhereClause: String, since: Instant?): String {
        val conditions = mutableListOf<String>()
        val base = baseWhereClause.trim().removePrefix("WHERE").trim()
        if (base.isNotEmpty()) conditions.add(base)
        if (since != null) {
            conditions.add("SystemModstamp > ${DateTimeFormatter.ISO_INSTANT.format(since)}")
        }
        return if (conditions.isEmpty()) "" else "WHERE ${conditions.joinToString(" AND ")}"
    }

    private fun upsertListingEntity(orgId: String, entityType: String, record: MetadataChangeDto, coverage: ApexCodeCoverageDto?) {
        acquireLock("listing:$entityType:$orgId:${record.id}")
        when (entityType) {
            "ApexClass" -> {
                val existing = classRepository.findByOrgIdAndSfdcId(orgId, record.id).orElse(null)
                val entity = existing ?: ApexClass(
                    orgId = orgId,
                    sfdcId = record.id,
                    name = record.name,
                    apiVersion = record.apiVersion,
                    status = record.status,
                    lengthWithoutComments = record.lengthWithoutComments,
                    lastModifiedDate = record.lastModifiedDate,
                    lastModifiedByName = record.lastModifiedBy?.name,
                    createdDate = record.createdDate,
                    createdByName = record.createdBy?.name,
                    numLinesCovered = coverage?.numLinesCovered,
                    numLinesUncovered = coverage?.numLinesUncovered
                )
                classRepository.save(
                    entity.copy(
                        name = record.name,
                        apiVersion = record.apiVersion,
                        status = record.status,
                        lengthWithoutComments = record.lengthWithoutComments ?: entity.lengthWithoutComments,
                        lastModifiedDate = record.lastModifiedDate,
                        lastModifiedByName = record.lastModifiedBy?.name,
                        createdDate = record.createdDate ?: entity.createdDate,
                        createdByName = record.createdBy?.name ?: entity.createdByName,
                        numLinesCovered = coverage?.numLinesCovered ?: entity.numLinesCovered,
                        numLinesUncovered = coverage?.numLinesUncovered ?: entity.numLinesUncovered
                    )
                )
            }
            "ApexTrigger" -> {
                val existing = triggerRepository.findByOrgIdAndSfdcId(orgId, record.id).orElse(null)
                val entity = existing ?: ApexTrigger(
                    orgId = orgId,
                    sfdcId = record.id,
                    name = record.name,
                    sobject = record.tableEnumOrId,
                    apiVersion = record.apiVersion,
                    status = record.status,
                    usageBeforeInsert = record.usageBeforeInsert,
                    usageBeforeUpdate = record.usageBeforeUpdate,
                    usageBeforeDelete = record.usageBeforeDelete,
                    usageAfterInsert = record.usageAfterInsert,
                    usageAfterUpdate = record.usageAfterUpdate,
                    usageAfterDelete = record.usageAfterDelete,
                    usageAfterUndelete = record.usageAfterUndelete,
                    lastModifiedDate = record.lastModifiedDate,
                    lastModifiedByName = record.lastModifiedBy?.name,
                    createdDate = record.createdDate,
                    createdByName = record.createdBy?.name,
                    numLinesCovered = coverage?.numLinesCovered,
                    numLinesUncovered = coverage?.numLinesUncovered
                )
                triggerRepository.save(
                    entity.copy(
                        name = record.name,
                        sobject = record.tableEnumOrId ?: entity.sobject,
                        apiVersion = record.apiVersion,
                        status = record.status,
                        usageBeforeInsert = record.usageBeforeInsert ?: entity.usageBeforeInsert,
                        usageBeforeUpdate = record.usageBeforeUpdate ?: entity.usageBeforeUpdate,
                        usageBeforeDelete = record.usageBeforeDelete ?: entity.usageBeforeDelete,
                        usageAfterInsert = record.usageAfterInsert ?: entity.usageAfterInsert,
                        usageAfterUpdate = record.usageAfterUpdate ?: entity.usageAfterUpdate,
                        usageAfterDelete = record.usageAfterDelete ?: entity.usageAfterDelete,
                        usageAfterUndelete = record.usageAfterUndelete ?: entity.usageAfterUndelete,
                        lastModifiedDate = record.lastModifiedDate,
                        lastModifiedByName = record.lastModifiedBy?.name,
                        createdDate = record.createdDate ?: entity.createdDate,
                        createdByName = record.createdBy?.name ?: entity.createdByName,
                        numLinesCovered = coverage?.numLinesCovered ?: entity.numLinesCovered,
                        numLinesUncovered = coverage?.numLinesUncovered ?: entity.numLinesUncovered
                    )
                )
            }
            "ApexPage" -> {
                val existing = apexPageRepository.findByOrgIdAndSfdcId(orgId, record.id).orElse(null)
                val entity = existing ?: ApexPage(
                    orgId = orgId,
                    sfdcId = record.id,
                    name = record.name,
                    apiVersion = record.apiVersion,
                    lastModifiedDate = record.lastModifiedDate,
                    lastModifiedByName = record.lastModifiedBy?.name,
                    createdDate = record.createdDate,
                    createdByName = record.createdBy?.name
                )
                apexPageRepository.save(
                    entity.copy(
                        name = record.name,
                        apiVersion = record.apiVersion,
                        lastModifiedDate = record.lastModifiedDate,
                        lastModifiedByName = record.lastModifiedBy?.name,
                        createdDate = record.createdDate ?: entity.createdDate,
                        createdByName = record.createdBy?.name ?: entity.createdByName
                    )
                )
            }
        }
    }

    private fun acquireLock(key: String) {
        jdbcTemplate.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", key)
    }

    private fun syncMetadataBody(
        entityType: String,
        sfdcId: String,
        apiName: String?,
        orgId: String,
        body: String?,
        apiVersion: Double?,
        lastModifiedDate: String?,
        lastModifiedByName: String?,
        source: String
    ) {
        if (body == null) return
        metadataRevisionStore.recordSnapshot(
            orgId = orgId,
            entityType = entityType,
            sfdcId = sfdcId,
            apiName = apiName,
            body = body,
            apiVersion = apiVersion,
            changedAt = parseSfdcDate(lastModifiedDate),
            changedByName = lastModifiedByName,
            source = source
        )
    }

    private companion object {
        const val WATERMARK_OVERLAP_SECONDS = 5L
    }

    private fun mapTriggerEvents(dto: ApexTriggerDto) = listOfNotNull(if (dto.usageBeforeInsert == true) "Before Insert" else null, if (dto.usageBeforeUpdate == true) "Before Update" else null, if (dto.usageBeforeDelete == true) "Before Delete" else null, if (dto.usageAfterInsert == true) "After Insert" else null, if (dto.usageAfterUpdate == true) "After Update" else null, if (dto.usageAfterDelete == true) "After Delete" else null, if (dto.usageAfterUndelete == true) "After Undelete" else null)
}
