package com.observability.sfdc.domain

import jakarta.persistence.*
import java.time.Instant

@Entity
@Table(
    name = "metadata_entity",
    uniqueConstraints = [
        UniqueConstraint(name = "uk_metadata_entity_org_type_sfdc", columnNames = ["org_id", "entity_type", "sfdc_id"])
    ]
)
data class MetadataEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,

    @Column(name = "org_id", nullable = false)
    val orgId: String,

    @Column(name = "entity_type", nullable = false)
    val entityType: String,

    @Column(name = "sfdc_id", nullable = false)
    val sfdcId: String,

    @Column(name = "api_name")
    val apiName: String? = null,

    @Column(name = "current_revision_id")
    val currentRevisionId: Long? = null,

    @Column(name = "deleted_at")
    val deletedAt: Instant? = null,

    @Column(name = "created_at", nullable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    val updatedAt: Instant = Instant.now()
)
