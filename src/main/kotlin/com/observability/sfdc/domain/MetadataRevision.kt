package com.observability.sfdc.domain

import jakarta.persistence.*
import java.time.Instant

@Entity
@Table(
    name = "metadata_revision",
    indexes = [Index(name = "idx_metadata_revision_entity", columnList = "entity_id")]
)
data class MetadataRevision(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,

    @Column(name = "entity_id", nullable = false)
    val entityId: Long,

    @Column(name = "revision_no", nullable = false)
    val revisionNo: Int,

    @Column(name = "content_hash", nullable = false)
    val contentHash: String,

    @Column(name = "prev_revision_id")
    val prevRevisionId: Long? = null,

    @Column(name = "changed_at")
    val changedAt: Instant? = null,

    @Column(name = "detected_at", nullable = false)
    val detectedAt: Instant = Instant.now(),

    @Column(name = "changed_by")
    val changedByName: String? = null,

    @Column(name = "source", nullable = false)
    val source: String,

    @Column(name = "api_version")
    val apiVersion: Double? = null,

    @Column(name = "size_bytes", nullable = false)
    val sizeBytes: Long
)
