package com.observability.sfdc.service

import com.observability.sfdc.domain.MetadataEntity
import com.observability.sfdc.domain.MetadataRevision
import com.observability.sfdc.exception.MinioServiceException
import com.observability.sfdc.repository.MetadataEntityRepository
import com.observability.sfdc.repository.MetadataPollWatermarkRepository
import com.observability.sfdc.repository.MetadataRevisionRepository
import com.observability.sfdc.service.impl.MetadataRevisionStore
import com.observability.sfdc.service.impl.MinioService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.Mockito.doThrow
import java.security.MessageDigest
import java.time.Instant
import java.util.Optional

class MetadataRevisionStoreTest {

    private lateinit var entityRepository: MetadataEntityRepository
    private lateinit var revisionRepository: MetadataRevisionRepository
    private lateinit var watermarkRepository: MetadataPollWatermarkRepository
    private lateinit var minioService: MinioService
    private lateinit var store: MetadataRevisionStore

    private val orgId = "00D000000000001"
    private val entityType = "ApexClass"
    private val sfdcId = "01p000000000001"

    @BeforeEach
    fun setUp() {
        entityRepository = mock(MetadataEntityRepository::class.java)
        revisionRepository = mock(MetadataRevisionRepository::class.java)
        watermarkRepository = mock(MetadataPollWatermarkRepository::class.java)
        minioService = mock(MinioService::class.java)
        store = MetadataRevisionStore(entityRepository, revisionRepository, watermarkRepository, minioService)
    }

    @Test
    fun `recordSnapshot skips write when content hash unchanged`() {
        val body = "public class Demo {}"
        val hash = sha256(body)
        val revision = MetadataRevision(
            id = 10L,
            entityId = 1L,
            revisionNo = 1,
            contentHash = hash,
            source = "baseline",
            sizeBytes = body.length.toLong()
        )
        val entity = MetadataEntity(
            id = 1L,
            orgId = orgId,
            entityType = entityType,
            sfdcId = sfdcId,
            apiName = "Demo",
            currentRevisionId = 10L
        )

        `when`(entityRepository.findByOrgIdAndEntityTypeAndSfdcId(orgId, entityType, sfdcId))
            .thenReturn(Optional.of(entity))
        `when`(revisionRepository.findById(10L)).thenReturn(Optional.of(revision))

        val result = store.recordSnapshot(
            orgId = orgId,
            entityType = entityType,
            sfdcId = sfdcId,
            apiName = "Demo",
            body = body,
            apiVersion = 60.0,
            changedAt = Instant.now(),
            changedByName = "Budi",
            source = "poll"
        )

        assertNull(result)
        verify(minioService, never()).uploadMetadataBlob(orgId, entityType, sfdcId, hash, body)
        verify(revisionRepository, never()).save(any())
    }

    @Test
    fun `recordSnapshot creates revision and updates current pointer when content changed`() {
        val oldBody = "public class Demo { void a() {} }"
        val newBody = "public class Demo { void b() {} }"
        val newHash = sha256(newBody)
        val oldRevision = MetadataRevision(
            id = 10L,
            entityId = 1L,
            revisionNo = 1,
            contentHash = sha256(oldBody),
            source = "baseline",
            sizeBytes = oldBody.length.toLong()
        )
        val entity = MetadataEntity(
            id = 1L,
            orgId = orgId,
            entityType = entityType,
            sfdcId = sfdcId,
            apiName = "Demo",
            currentRevisionId = 10L
        )

        `when`(entityRepository.findByOrgIdAndEntityTypeAndSfdcId(orgId, entityType, sfdcId))
            .thenReturn(Optional.of(entity))
        `when`(revisionRepository.findById(10L)).thenReturn(Optional.of(oldRevision))
        `when`(revisionRepository.save(any())).thenAnswer { invocation ->
            (invocation.arguments[0] as MetadataRevision).copy(id = 20L)
        }
        `when`(entityRepository.save(any())).thenAnswer { invocation -> invocation.arguments[0] as MetadataEntity }

        val result = store.recordSnapshot(
            orgId = orgId,
            entityType = entityType,
            sfdcId = sfdcId,
            apiName = "Demo",
            body = newBody,
            apiVersion = 61.0,
            changedAt = Instant.now(),
            changedByName = "Budi",
            source = "poll"
        )

        assertNotNull(result)
        assertEquals(20L, result?.id)
        assertEquals(2, result?.revisionNo)
        assertEquals(newHash, result?.contentHash)
        assertEquals(10L, result?.prevRevisionId)
        verify(minioService).uploadMetadataBlob(orgId, entityType, sfdcId, newHash, newBody)

        val entityCaptor = ArgumentCaptor.forClass(MetadataEntity::class.java)
        verify(entityRepository).save(entityCaptor.capture())
        assertEquals(20L, entityCaptor.value.currentRevisionId)
    }

    @Test
    fun `getRevisionBody does not expose another org's metadata`() {
        `when`(entityRepository.findByOrgIdAndEntityTypeAndSfdcId("00DOTHER0000001", entityType, sfdcId))
            .thenReturn(Optional.empty())

        val body = store.getRevisionBody("00DOTHER0000001", entityType, sfdcId, 10L)

        assertNull(body)
        verify(minioService, never()).downloadMetadataBlob("00DOTHER0000001", entityType, sfdcId, "hash")
    }

    @Test
    fun `recordSnapshot fails without creating revision when blob upload fails`() {
        val body = "public class Demo {}"
        val entity = MetadataEntity(
            id = 1L,
            orgId = orgId,
            entityType = entityType,
            sfdcId = sfdcId,
            apiName = "Demo"
        )

        `when`(entityRepository.findByOrgIdAndEntityTypeAndSfdcId(orgId, entityType, sfdcId))
            .thenReturn(Optional.of(entity))
        doThrow(MinioServiceException("upload failed", "uploadMetadataBlob"))
            .`when`(minioService)
            .uploadMetadataBlob(orgId, entityType, sfdcId, sha256(body), body)

        assertThrows(MinioServiceException::class.java) {
            store.recordSnapshot(
                orgId = orgId,
                entityType = entityType,
                sfdcId = sfdcId,
                apiName = "Demo",
                body = body,
                apiVersion = 60.0,
                changedAt = Instant.now(),
                changedByName = "Budi",
                source = "poll"
            )
        }

        verify(revisionRepository, never()).save(any())
    }

    private fun sha256(body: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(body.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
