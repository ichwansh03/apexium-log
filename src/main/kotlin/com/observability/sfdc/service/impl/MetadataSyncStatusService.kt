package com.observability.sfdc.service.impl

import com.observability.sfdc.dto.MetadataSyncStatusDto
import com.observability.sfdc.dto.MetadataSyncTypeStatusDto
import org.springframework.stereotype.Service
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

@Service
class MetadataSyncStatusService {
    private val statuses = ConcurrentHashMap<String, ConcurrentHashMap<String, MetadataSyncTypeStatusDto>>()

    fun markRunning(orgId: String, entityType: String, source: String) {
        update(orgId, entityType) {
            MetadataSyncTypeStatusDto(
                entityType = entityType,
                status = "IN_PROGRESS",
                source = source,
                startedAt = Instant.now()
            )
        }
    }

    fun updateProgress(orgId: String, entityType: String, processed: Int, changed: Int, failed: Int = 0) {
        update(orgId, entityType) { current ->
            current?.copy(
                status = "IN_PROGRESS",
                processed = processed,
                changed = changed,
                failed = failed
            ) ?: MetadataSyncTypeStatusDto(
                entityType = entityType,
                status = "IN_PROGRESS",
                processed = processed,
                changed = changed,
                failed = failed,
                startedAt = Instant.now()
            )
        }
    }

    fun markCompleted(orgId: String, entityType: String, processed: Int, changed: Int, failed: Int = 0, source: String? = null) {
        update(orgId, entityType) { current ->
            (current ?: MetadataSyncTypeStatusDto(entityType = entityType, status = "COMPLETED"))
                .copy(
                    status = if (failed > 0) "FAILED" else "COMPLETED",
                    source = source ?: current?.source,
                    processed = processed,
                    changed = changed,
                    failed = failed,
                    error = if (failed > 0) "$failed record(s) failed" else null,
                    completedAt = Instant.now()
                )
        }
    }

    fun markFailed(orgId: String, entityType: String, error: String, processed: Int = 0, changed: Int = 0) {
        update(orgId, entityType) { current ->
            (current ?: MetadataSyncTypeStatusDto(entityType = entityType, status = "FAILED"))
                .copy(
                    status = "FAILED",
                    processed = processed,
                    changed = changed,
                    error = error,
                    completedAt = Instant.now()
                )
        }
    }

    fun getStatus(orgId: String): MetadataSyncStatusDto {
        val orgStatuses = statuses[orgId]?.values?.sortedBy { it.entityType } ?: emptyList()
        return MetadataSyncStatusDto(
            orgId = orgId,
            syncing = orgStatuses.any { it.status == "IN_PROGRESS" },
            statuses = orgStatuses
        )
    }

    private fun update(orgId: String, entityType: String, transform: (MetadataSyncTypeStatusDto?) -> MetadataSyncTypeStatusDto) {
        val orgMap = statuses.computeIfAbsent(orgId) { ConcurrentHashMap() }
        orgMap.compute(entityType) { _, current -> transform(current) }
    }
}
