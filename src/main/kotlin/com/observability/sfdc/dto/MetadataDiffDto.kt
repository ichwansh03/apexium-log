package com.observability.sfdc.dto

import java.time.Instant

data class MetadataDiffDto(
    val previousBody: String,
    val latestBody: String,
    val fromRevisionId: Long? = null,
    val toRevisionId: Long? = null,
    val fromChangedAt: Instant? = null,
    val toChangedAt: Instant? = null
)
