package com.observability.sfdc.repository

import com.observability.sfdc.domain.MetadataEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository
import java.util.*

@Repository
interface MetadataEntityRepository : JpaRepository<MetadataEntity, Long> {
    fun findByOrgIdAndEntityTypeAndSfdcId(orgId: String, entityType: String, sfdcId: String): Optional<MetadataEntity>
    fun findAllByOrgIdAndEntityType(orgId: String, entityType: String): List<MetadataEntity>
}
