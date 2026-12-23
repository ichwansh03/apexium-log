package com.observability.sfdc.service

interface MetadataCaptureService {
    fun captureIncrementalChanges(batchSize: Int = 200): Map<String, Int>
}
