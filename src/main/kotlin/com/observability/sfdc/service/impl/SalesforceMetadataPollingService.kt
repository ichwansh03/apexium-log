package com.observability.sfdc.service.impl

import com.observability.sfdc.service.MetadataCaptureService
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service

@Service
class SalesforceMetadataPollingService(
    private val metadataCaptureService: MetadataCaptureService,
    @Value($$"${metadata.poll.batch-size:200}") private val batchSize: Int
) {
    private val logger = LoggerFactory.getLogger(SalesforceMetadataPollingService::class.java)

    @Scheduled(fixedRateString = $$"${metadata.poll.rate}")
    fun pollMetadata() {
        logger.info("Starting incremental Salesforce metadata capture cycle...")
        try {
            val results = metadataCaptureService.captureIncrementalChanges(batchSize)
            logger.info("Metadata capture complete: {}", results)
        } catch (e: Exception) {
            logger.error("Critical error during Salesforce metadata capture: ${e.message}", e)
        }
    }
}
