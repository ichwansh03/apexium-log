package com.observability.sfdc.domain

import jakarta.persistence.*

@Entity
@Table(name = "apex_pages")
data class ApexPage(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,

    @Column(name = "org_id", nullable = true, columnDefinition = "VARCHAR(18) DEFAULT 'UNKNOWN'")
    val orgId: String?,

    @Column(name = "sfdc_id", unique = true)
    val sfdcId: String,

    val name: String?,
    val apiVersion: Double?,
    val status: String? = null,
    val lastModifiedDate: String?,
    val lastModifiedByName: String?,
    val createdDate: String?,
    val createdByName: String?,

    @Column(columnDefinition = "TEXT")
    val markup: String? = null
)
