package com.observability.sfdc.repository

import com.observability.sfdc.domain.MetadataRevision
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository

@Repository
interface MetadataRevisionRepository : JpaRepository<MetadataRevision, Long> {
    fun findByEntityIdOrderByRevisionNoDesc(entityId: Long): List<MetadataRevision>
    fun findByIdAndEntityId(id: Long, entityId: Long): MetadataRevision?
    fun findTopByEntityIdOrderByRevisionNoDesc(entityId: Long): MetadataRevision?
}
