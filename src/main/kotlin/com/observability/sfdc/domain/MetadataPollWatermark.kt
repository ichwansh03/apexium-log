package com.observability.sfdc.domain

import jakarta.persistence.*
import java.time.Instant

@Entity
@Table(
    name = "metadata_poll_watermark",
    uniqueConstraints = [
        UniqueConstraint(name = "uk_metadata_watermark_org_type", columnNames = ["org_id", "entity_type"])
    ]
)
data class MetadataPollWatermark(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,

    @Column(name = "org_id", nullable = false)
    val orgId: String,

    @Column(name = "entity_type", nullable = false)
    val entityType: String,

    @Column(name = "watermark")
    val watermark: Instant? = null,

    @Column(name = "updated_at", nullable = false)
    val updatedAt: Instant = Instant.now()
)
