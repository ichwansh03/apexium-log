package com.observability.sfdc.service.impl

import com.observability.sfdc.domain.MetadataRevision
import com.observability.sfdc.dto.MetadataDiffDto
import com.observability.sfdc.dto.MetadataHistoryDto
import com.observability.sfdc.exception.ResourceNotFoundException
import com.observability.sfdc.exception.ValidationException
import com.observability.sfdc.service.MetadataHistoryService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

@Service
class MetadataHistoryServiceImpl(
    private val revisionStore: MetadataRevisionStore,
    private val orgContextService: OrgContextService
) : MetadataHistoryService {

    private val logger = LoggerFactory.getLogger(MetadataHistoryServiceImpl::class.java)

    override fun getHistory(entityType: String, sfdcId: String): List<MetadataHistoryDto> {
        validateEntityType(entityType)
        val orgId = orgContextService.getActiveOrgId()
        return revisionStore.getHistory(orgId, entityType, sfdcId)
            .map { revision ->
                MetadataHistoryDto(
                    id = revision.id,
                    sfdcId = sfdcId,
                    entityType = entityType,
                    revisionNo = revision.revisionNo,
                    contentHash = revision.contentHash,
                    changedAt = revision.changedAt,
                    changedByName = revision.changedByName,
                    createdAt = revision.detectedAt,
                    source = revision.source,
                    apiVersion = revision.apiVersion
                )
            }
    }

    override fun getDiff(entityType: String, sfdcId: String, historyId: Long): MetadataDiffDto? {
        validateEntityType(entityType)
        val orgId = orgContextService.getActiveOrgId()
        val fromRevision = revisionStore.getRevision(orgId, entityType, sfdcId, historyId)
            ?: throw ResourceNotFoundException("Revision not found", "MetadataRevision", "$sfdcId/$historyId")
        val fromBody = revisionStore.getRevisionBody(orgId, entityType, sfdcId, historyId)
            ?: throw ResourceNotFoundException("Revision body not found in MinIO", "MetadataRevision", "$sfdcId/$historyId")
        val toRevision = revisionStore.getCurrentRevision(orgId, entityType, sfdcId)
            ?: throw ResourceNotFoundException("Current revision not found", "MetadataRevision", sfdcId)
        val toBody = revisionStore.getCurrentBody(orgId, entityType, sfdcId)
            ?: throw ResourceNotFoundException("Current body not found in MinIO", "MetadataRevision", sfdcId)

        return MetadataDiffDto(
            previousBody = fromBody,
            latestBody = toBody,
            fromRevisionId = fromRevision.id,
            toRevisionId = toRevision.id,
            fromChangedAt = fromRevision.changedAt,
            toChangedAt = toRevision.changedAt
        )
    }

    override fun getDiffBetweenHistory(
        entityType: String,
        sfdcId: String,
        fromHistoryId: Long,
        toHistoryId: Long
    ): MetadataDiffDto? = getDiffBetweenRevisions(entityType, sfdcId, fromHistoryId, toHistoryId)

    override fun getDiffBetweenRevisions(
        entityType: String,
        sfdcId: String,
        fromRevisionId: Long,
        toRevisionId: Long
    ): MetadataDiffDto? {
        validateEntityType(entityType)
        val orgId = orgContextService.getActiveOrgId()
        val fromRevision = revisionStore.getRevision(orgId, entityType, sfdcId, fromRevisionId)
            ?: throw ResourceNotFoundException("From revision not found", "MetadataRevision", "$sfdcId/$fromRevisionId")
        val toRevision = revisionStore.getRevision(orgId, entityType, sfdcId, toRevisionId)
            ?: throw ResourceNotFoundException("To revision not found", "MetadataRevision", "$sfdcId/$toRevisionId")
        val fromBody = revisionStore.getRevisionBody(orgId, entityType, sfdcId, fromRevisionId)
            ?: throw ResourceNotFoundException("From revision body not found in MinIO", "MetadataRevision", "$sfdcId/$fromRevisionId")
        val toBody = revisionStore.getRevisionBody(orgId, entityType, sfdcId, toRevisionId)
            ?: throw ResourceNotFoundException("To revision body not found in MinIO", "MetadataRevision", "$sfdcId/$toRevisionId")

        return MetadataDiffDto(
            previousBody = fromBody,
            latestBody = toBody,
            fromRevisionId = fromRevision.id,
            toRevisionId = toRevision.id,
            fromChangedAt = fromRevision.changedAt,
            toChangedAt = toRevision.changedAt
        )
    }

    override fun getDefaultDiff(entityType: String, sfdcId: String): MetadataDiffDto? {
        validateEntityType(entityType)
        val orgId = orgContextService.getActiveOrgId()
        val history = revisionStore.getHistory(orgId, entityType, sfdcId)
        if (history.isEmpty()) return null
        val latest = history.first()
        val previous = history.getOrNull(1) ?: latest
        return getDiffBetweenRevisions(entityType, sfdcId, previous.id!!, latest.id!!)
    }

    private fun validateEntityType(type: String) {
        if (type !in SUPPORTED_TYPES) {
            throw ValidationException(
                "Invalid metadata type: $type. Must be one of ${SUPPORTED_TYPES.joinToString()}",
                "type"
            )
        }
    }

    companion object {
        val SUPPORTED_TYPES = setOf("ApexClass", "ApexTrigger", "ApexPage")
    }
}
