package com.observability.sfdc.service.impl

import com.observability.sfdc.domain.MetadataEntity
import com.observability.sfdc.domain.MetadataPollWatermark
import com.observability.sfdc.domain.MetadataRevision
import com.observability.sfdc.repository.MetadataEntityRepository
import com.observability.sfdc.repository.MetadataPollWatermarkRepository
import com.observability.sfdc.repository.MetadataRevisionRepository
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.time.Instant

@Service
class MetadataRevisionStore(
    private val entityRepository: MetadataEntityRepository,
    private val revisionRepository: MetadataRevisionRepository,
    private val watermarkRepository: MetadataPollWatermarkRepository,
    private val minioService: MinioService,
    private val jdbcTemplate: JdbcTemplate? = null
) {

    @Transactional
    fun recordSnapshot(
        orgId: String,
        entityType: String,
        sfdcId: String,
        apiName: String?,
        body: String,
        apiVersion: Double?,
        changedAt: Instant?,
        changedByName: String?,
        source: String
    ): MetadataRevision? {
        acquireLock("metadata:$orgId:$entityType:$sfdcId")
        val contentHash = sha256(body)
        val existingEntity = entityRepository.findByOrgIdAndEntityTypeAndSfdcId(orgId, entityType, sfdcId).orElse(null)
        val entity = existingEntity ?: entityRepository.save(
            MetadataEntity(
                orgId = orgId,
                entityType = entityType,
                sfdcId = sfdcId,
                apiName = apiName,
                createdAt = Instant.now(),
                updatedAt = Instant.now()
            )
        )

        val currentRevision = entity.currentRevisionId
            ?.let { revisionRepository.findById(it).orElse(null) }

        if (currentRevision?.contentHash == contentHash) {
            if (apiName != null && entity.apiName != apiName) {
                entityRepository.save(entity.copy(apiName = apiName, updatedAt = Instant.now()))
            }
            return null
        }

        // Upload before writing DB so a failed upload never creates a dangling revision row.
        minioService.uploadMetadataBlob(orgId, entityType, sfdcId, contentHash, body)

        val revision = revisionRepository.save(
            MetadataRevision(
                entityId = entity.id!!,
                revisionNo = (currentRevision?.revisionNo ?: 0) + 1,
                contentHash = contentHash,
                prevRevisionId = currentRevision?.id,
                changedAt = changedAt,
                detectedAt = Instant.now(),
                changedByName = changedByName,
                source = source,
                apiVersion = apiVersion,
                sizeBytes = body.toByteArray(Charsets.UTF_8).size.toLong()
            )
        )

        entityRepository.save(
            entity.copy(
                apiName = apiName ?: entity.apiName,
                currentRevisionId = revision.id,
                deletedAt = null,
                updatedAt = Instant.now()
            )
        )
        return revision
    }

    fun getHistory(orgId: String, entityType: String, sfdcId: String): List<MetadataRevision> {
        val entity = entityRepository.findByOrgIdAndEntityTypeAndSfdcId(orgId, entityType, sfdcId).orElse(null)
            ?: return emptyList()
        return revisionRepository.findByEntityIdOrderByRevisionNoDesc(entity.id!!)
    }

    fun getCurrentRevision(orgId: String, entityType: String, sfdcId: String): MetadataRevision? {
        val entity = entityRepository.findByOrgIdAndEntityTypeAndSfdcId(orgId, entityType, sfdcId).orElse(null)
            ?: return null
        return entity.currentRevisionId?.let { revisionRepository.findById(it).orElse(null) }
    }

    fun getRevision(orgId: String, entityType: String, sfdcId: String, revisionId: Long): MetadataRevision? {
        val entity = entityRepository.findByOrgIdAndEntityTypeAndSfdcId(orgId, entityType, sfdcId).orElse(null)
            ?: return null
        return revisionRepository.findByIdAndEntityId(revisionId, entity.id!!)
    }

    fun getRevisionBody(orgId: String, entityType: String, sfdcId: String, revisionId: Long): String? {
        val revision = getRevision(orgId, entityType, sfdcId, revisionId) ?: return null
        return minioService.downloadMetadataBlob(orgId, entityType, sfdcId, revision.contentHash)
    }

    fun getCurrentBody(orgId: String, entityType: String, sfdcId: String): String? {
        val revision = getCurrentRevision(orgId, entityType, sfdcId) ?: return null
        return minioService.downloadMetadataBlob(orgId, entityType, sfdcId, revision.contentHash)
    }

    fun getWatermark(orgId: String, entityType: String): Instant? {
        return watermarkRepository.findByOrgIdAndEntityType(orgId, entityType)?.watermark
    }

    @Transactional
    fun saveWatermark(orgId: String, entityType: String, watermark: Instant) {
        acquireLock("watermark:$orgId:$entityType")
        val existing = watermarkRepository.findByOrgIdAndEntityType(orgId, entityType)
        if (existing == null) {
            watermarkRepository.save(
                MetadataPollWatermark(orgId = orgId, entityType = entityType, watermark = watermark, updatedAt = Instant.now())
            )
        } else {
            watermarkRepository.save(existing.copy(watermark = watermark, updatedAt = Instant.now()))
        }
    }

    @Transactional
    fun markDeleted(orgId: String, entityType: String, sfdcId: String) {
        val entity = entityRepository.findByOrgIdAndEntityTypeAndSfdcId(orgId, entityType, sfdcId).orElse(null)
            ?: return
        entityRepository.save(entity.copy(deletedAt = Instant.now(), updatedAt = Instant.now()))
    }

    private fun acquireLock(key: String) {
        jdbcTemplate?.queryForList(
            "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
            key
        )
    }

    private fun sha256(body: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(body.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
