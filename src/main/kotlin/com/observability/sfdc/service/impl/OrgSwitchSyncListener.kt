package com.observability.sfdc.service.impl

import com.observability.sfdc.service.MetadataCaptureService
import org.slf4j.LoggerFactory
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Component

@Component
class OrgSwitchSyncListener(
    private val metadataCaptureService: MetadataCaptureService,
    private val orgContextService: OrgContextService
) {
    private val logger = LoggerFactory.getLogger(OrgSwitchSyncListener::class.java)

    @Async
    @EventListener
    fun onOrgSwitched(event: OrgSwitchedEvent) {
        if (orgContextService.getActiveOrgId() != event.orgId) return
        logger.info("Org switched to ${event.orgId}; starting immediate metadata sync.")
        try {
            val results = metadataCaptureService.captureIncrementalChanges()
            logger.info("Org switch metadata sync for ${event.orgId} complete: {}", results)
        } catch (e: Exception) {
            logger.error("Org switch metadata sync failed for ${event.orgId}: ${e.message}", e)
        }
    }
}
