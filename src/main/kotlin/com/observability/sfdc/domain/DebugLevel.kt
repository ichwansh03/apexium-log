package com.observability.sfdc.domain

import jakarta.persistence.*

@Entity
@Table(
    name = "debug_levels",
    uniqueConstraints = [
        UniqueConstraint(name = "uk_debug_levels_org_sfdc", columnNames = ["org_id", "sfdc_id"])
    ]
)
data class DebugLevel(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,

    @Column(name = "org_id", nullable = true, columnDefinition = "VARCHAR(18) DEFAULT 'UNKNOWN'")
    val orgId: String?,

    @Column(name = "sfdc_id", nullable = false)
    val sfdcId: String,

    val developerName: String?,
    val masterLabel: String?,
    val apexCode: String?,
    val apexProfiling: String?,
    val callout: String?,
    val database: String?,
    val system: String?,
    val validation: String?,
    val visualforce: String?,
    val workflow: String?
)
