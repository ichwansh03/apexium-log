package com.observability.sfdc.domain

import jakarta.persistence.*

@Entity
@Table(
    name = "reports",
    uniqueConstraints = [
        UniqueConstraint(name = "uk_reports_org_sfdc", columnNames = ["org_id", "sfdc_id"])
    ]
)
data class Report(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,

    @Column(name = "org_id", nullable = true, columnDefinition = "VARCHAR(18) DEFAULT 'UNKNOWN'")
    val orgId: String?,

    @Column(name = "sfdc_id", nullable = false)
    val sfdcId: String,

    val name: String?,
    val developerName: String?,
    val folderName: String?,
    val createdDate: String?,
    val createdByName: String?,
    val lastModifiedDate: String?,
    val lastModifiedByName: String?
)
