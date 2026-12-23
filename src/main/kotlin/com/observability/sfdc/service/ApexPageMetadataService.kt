package com.observability.sfdc.service

import com.observability.sfdc.domain.ApexPage
import com.observability.sfdc.dto.ApexPageDto

interface ApexPageMetadataService {
    fun getAllApexPages(name: String? = null, limit: Int = 10, offset: Int = 0): List<ApexPageDto>
    fun fetchApexPagesFromSalesforce(name: String? = null, limit: Int = 10, offset: Int = 0): List<ApexPageDto>
    fun countApexPagesFromSalesforce(): Int
    fun searchApexPages(name: String? = null, limit: Int = 10, offset: Int = 0): List<ApexPage>
    fun syncApexPagesToDatabase(dtos: List<ApexPageDto>)
}
