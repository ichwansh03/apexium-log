package com.observability.sfdc.repository

import com.observability.sfdc.domain.MetadataPollWatermark
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository

@Repository
interface MetadataPollWatermarkRepository : JpaRepository<MetadataPollWatermark, Long> {
    fun findByOrgIdAndEntityType(orgId: String, entityType: String): MetadataPollWatermark?
}
