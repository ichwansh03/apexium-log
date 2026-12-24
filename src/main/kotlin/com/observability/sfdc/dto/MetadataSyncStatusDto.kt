package com.observability.sfdc.dto

import java.time.Instant

data class MetadataSyncStatusDto(
    val orgId: String,
    val syncing: Boolean,
    val statuses: List<MetadataSyncTypeStatusDto>
)

data class MetadataSyncTypeStatusDto(
    val entityType: String,
    val status: String,
    val source: String? = null,
    val processed: Int = 0,
    val changed: Int = 0,
    val failed: Int = 0,
    val error: String? = null,
    val startedAt: Instant? = null,
    val completedAt: Instant? = null
)
