package com.observability.sfdc.domain

import jakarta.persistence.*

@Entity
@Table(
    name = "apex_classes",
    uniqueConstraints = [
        UniqueConstraint(name = "uk_apex_classes_org_sfdc", columnNames = ["org_id", "sfdc_id"])
    ]
)
data class ApexClass(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,

    @Column(name = "org_id", nullable = true, columnDefinition = "VARCHAR(18) DEFAULT 'UNKNOWN'")
    val orgId: String?,

    @Column(name = "sfdc_id", nullable = false)
    val sfdcId: String,

    val name: String?,
    val apiVersion: Double?,
    val status: String?,
    val lengthWithoutComments: Int?,
    val lastModifiedDate: String?,
    val lastModifiedByName: String?,
    val createdDate: String?,
    val createdByName: String?,
    
    val numLinesCovered: Int? = null,
    val numLinesUncovered: Int? = null,

    @Column(columnDefinition = "TEXT")
    val body: String? = null
)
